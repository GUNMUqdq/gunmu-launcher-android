package com.tungsten.fcl.social

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.terracotta.TerracottaState
import com.tungsten.fcl.util.LegalAgreement
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 棍木启动器 · 好友 / 私聊 / 组队管理器（单例，主进程内共享）。
 *
 * 基于公共 MQTT 3.1.1 中转（无需玩家注册或自建服务器）：
 * - 身份：安装时生成 8 位好友码（显示为 XXXX-XXXX），昵称默认取当前 MC 角色名，可修改。
 * - 好友申请/回执、私聊：写入收件人 inbox/<uid>/<msgId> 的 retained 消息，离线也能收到；
 *   接收方消费后立即发布空 retained 清除并本地去重，ACK 走非 retained ack 主题回「已送达」。
 * - 在线状态：pres/<uid> retained 心跳（20 秒）+ MQTT 遗嘱离线消息（LWT），好友上线/掉线自动刷新。
 * - 组队：party/<code> 群聊（非 retained）+ party_in/<code>/<uid> 成员心跳 + party_room/<code> 当前联机房间号。
 */
class FriendManager private constructor(private val appContext: Context) {

    data class Friend(
        val uid: String,
        var name: String,
        val addedAt: Long = System.currentTimeMillis(),
        val stranger: Boolean = false
    )

    data class PendingReq(val uid: String, val name: String, val ts: Long)

    data class ChatMsg(
        val id: String,
        val from: String,
        val name: String,
        val to: String,
        val text: String,
        val kind: String = "text",       // text / room / party_card
        val room: String = "",           // kind=room 时的联机房间号；party_card 时附带的联机房间号
        val partyCode: String = "",      // kind=party_card 时的队伍码
        val partyName: String = "",
        val ts: Long,
        val fromMe: Boolean,
        var delivered: Boolean = false
    )

    data class PartyMember(val uid: String, val name: String, val ts: Long, val mc: String, val online: Boolean)

    interface Callback {
        fun onConnectionChanged(connected: Boolean) {}
        fun onFriendsChanged() {}
        fun onRequestsChanged() {}
        fun onChatChanged(peerUid: String) {}
        fun onPartyChanged() {}
        fun onUnreadChanged() {}
        /** kind: chat / request / invite / sys */
        fun onBanner(title: String, message: String, kind: String, targetId: String, extra: String) {}
    }

    private val lock = Any()
    private val prefs = appContext.getSharedPreferences("gunmu_social", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GunMuSocial-IO").apply { isDaemon = true }
    }
    private val timerExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "GunMuSocial-Timer").apply { isDaemon = true }
    }

    private val callbacks = java.util.concurrent.CopyOnWriteArrayList<Callback>()
    private val processedIds = LinkedHashSet<String>()
    private val msgIndex = HashMap<String, String>() // msgId -> peerUid

    val friends = LinkedHashMap<String, Friend>()
    private val presence = ConcurrentHashMap<String, Triple<Long, Boolean, String>>() // uid -> (ts, off, mc)
    val unread = HashMap<String, Int>()
    val pendingRequests = LinkedHashMap<String, PendingReq>()
    val chats = HashMap<String, MutableList<ChatMsg>>()
    private val knownNames = HashMap<String, String>()

    val partyMembers = ConcurrentHashMap<String, PartyMember>()
    val partyMessages = ArrayList<ChatMsg>()

    @Volatile
    var partyCode: String = ""
        private set
    @Volatile
    var partyName: String = ""
        private set
    @Volatile
    var partyRoomCode: String = ""
        private set

    @Volatile
    var started: Boolean = false
        private set

    @Volatile
    var mqttConnected: Boolean = false
        private set

    var myUid: String = ""
        private set
    var myName: String = ""
        private set

    private var mqtt: MiniMqtt? = null
    private var lastBannerAt = 0L
    private var explicitPartyJoined = false

    companion object {
        private const val ROOT = "gunmu-launcher/v1"
        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

        @Volatile
        private var instance: FriendManager? = null

        @JvmStatic
        fun getInstance(context: Context): FriendManager =
            instance ?: synchronized(this) {
                instance ?: FriendManager(context.applicationContext).also { instance = it }
            }

        private fun randomCode(len: Int): String {
            val sb = StringBuilder()
            repeat(len) { sb.append(ALPHABET[Random.nextInt(ALPHABET.length)]) }
            return sb.toString()
        }

        fun normalizeCode(raw: String): String =
            raw.trim().uppercase().replace("-", "").replace(" ", "")

        fun formatFriendCode(uid: String): String =
            if (uid.length == 8) "${uid.take(4)}-${uid.drop(4)}" else uid

        private fun newMsgId(): String =
            UUID.randomUUID().toString().replace("-", "").take(20)
    }

    fun addCallback(cb: Callback) {
        if (!callbacks.contains(cb)) callbacks.add(cb)
    }

    fun removeCallback(cb: Callback) {
        callbacks.remove(cb)
    }

    private fun postOnMain(block: () -> Unit) {
        mainHandler.post { block() }
    }

    private fun notifyConnection() = postOnMain {
        callbacks.forEach { runCatching { it.onConnectionChanged(mqttConnected) } }
    }

    private fun notifyFriends() = postOnMain {
        callbacks.forEach { runCatching { it.onFriendsChanged() } }
    }

    private fun notifyRequests() = postOnMain {
        callbacks.forEach { runCatching { it.onRequestsChanged() } }
    }

    private fun notifyChat(peer: String) = postOnMain {
        callbacks.forEach { runCatching { it.onChatChanged(peer) } }
    }

    private fun notifyParty() = postOnMain {
        callbacks.forEach { runCatching { it.onPartyChanged() } }
    }

    private fun notifyUnread() = postOnMain {
        callbacks.forEach { runCatching { it.onUnreadChanged() } }
    }

    private fun emitBanner(title: String, message: String, kind: String, targetId: String, extra: String = "") {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (now - lastBannerAt < 3500) return // 限频，避免离线消息批量到达刷屏
            lastBannerAt = now
        }
        postOnMain {
            callbacks.forEach { runCatching { it.onBanner(title, message, kind, targetId, extra) } }
        }
    }

    /** 启动消息服务（幂等）；用户未同意隐私协议前不联网 */
    fun start() {
        if (!LegalAgreement.isAccepted(appContext)) return
        synchronized(lock) {
            if (started) return
            loadLocked()
            started = true
            val willJson = JsonObject().apply {
                addProperty("uid", myUid)
                addProperty("off", true)
                addProperty("ts", System.currentTimeMillis())
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val client = MiniMqtt("gunmu_$myUid", "$ROOT/pres/$myUid", willJson, object : MiniMqtt.Listener {
                override fun onConnected(client: MiniMqtt) {
                    mqttConnected = true
                    client.subscribe("$ROOT/inbox/$myUid/+")
                    client.subscribe("$ROOT/ack/$myUid")
                    synchronized(lock) {
                        friends.keys.forEach { client.subscribe("$ROOT/pres/$it") }
                    }
                    publishPresence(client)
                    if (partyCode.isNotEmpty()) {
                        subscribePartyTopics(client, partyCode)
                        publishPartyPresence(client)
                    }
                    notifyConnection()
                }

                override fun onDisconnected() {
                    mqttConnected = false
                    notifyConnection()
                }

                override fun onMessage(topic: String, payload: ByteArray, retained: Boolean) {
                    ioExecutor.execute {
                        try {
                            handleTopic(topic, payload)
                        } catch (_: Throwable) {
                        }
                    }
                }
            })
            mqtt = client
            timerExecutor.scheduleWithFixedDelay({
                try {
                    if (mqttConnected) {
                        publishPresence(client)
                        if (partyCode.isNotEmpty()) publishPartyPresence(client)
                    }
                    sweepPresence()
                } catch (_: Throwable) {
                }
            }, 20, 20, TimeUnit.SECONDS)
            timerExecutor.scheduleWithFixedDelay({
                try {
                    sweepPresence()
                } catch (_: Throwable) {
                }
            }, 10, 15, TimeUnit.SECONDS)
        }
    }

    private fun publishPresence(client: MiniMqtt? = mqtt) {
        val target = client ?: return
        val json = JsonObject().apply {
            addProperty("uid", myUid)
            addProperty("name", myName)
            addProperty("ts", System.currentTimeMillis())
            addProperty("off", false)
            addProperty("mc", currentMcVersion())
        }.toString().toByteArray(StandardCharsets.UTF_8)
        target.publish("$ROOT/pres/$myUid", json, qos = 1, retain = true)
    }

    private fun currentMcVersion(): String = runCatching {
        Profiles.getSelectedVersion() ?: ""
    }.getOrDefault("")

    private fun defaultPlayerName(): String {
        val name = runCatching {
            Accounts.getSelectedAccount()?.let { acc -> acc.character.ifBlank { acc.username } }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() }?.take(20) ?: "玩家${myUid.takeLast(4)}"
    }

    private fun loadLocked() {
        myUid = prefs.getString("my_uid", null)?.takeIf { it.length >= 6 } ?: randomCode(8).also {
            prefs.edit().putString("my_uid", it).apply()
        }
        myName = prefs.getString("my_name", null)?.takeIf { it.isNotBlank() } ?: defaultPlayerName()

        try {
            val fType = object : TypeToken<List<Friend>>() {}.type
            val list: List<Friend>? = gson.fromJson(prefs.getString("friends_json", null), fType)
            if (list != null) for (f in list) friends[f.uid] = f
        } catch (_: Throwable) {
        }
        try {
            val uType = object : TypeToken<Map<String, Int>>() {}.type
            val map: Map<String, Int>? = gson.fromJson(prefs.getString("unread_json", null), uType)
            if (map != null) unread.putAll(map)
        } catch (_: Throwable) {
        }
        try {
            val rType = object : TypeToken<List<PendingReq>>() {}.type
            val reqs: List<PendingReq>? = gson.fromJson(prefs.getString("reqs_json", null), rType)
            if (reqs != null) for (r in reqs) pendingRequests[r.uid] = r
        } catch (_: Throwable) {
        }
        try {
            val cType = object : TypeToken<Map<String, MutableList<ChatMsg>>>() {}.type
            val cm: Map<String, MutableList<ChatMsg>>? = gson.fromJson(prefs.getString("chats_json", null), cType)
            if (cm != null) {
                for ((k, v) in cm) {
                    val list = ArrayList(v)
                    chats[k] = list
                    for (m in list) msgIndex[m.id] = k
                }
            }
        } catch (_: Throwable) {
        }
        prefs.getString("processed_ids", null)?.let { s ->
            if (s.isNotEmpty()) processedIds.addAll(s.split(','))
        }
        partyCode = prefs.getString("party_code", "") ?: ""
        partyName = prefs.getString("party_name", "") ?: ""
    }

    private fun saveFriendsLocked() {
        prefs.edit().putString("friends_json", gson.toJson(friends.values.toList())).apply()
    }

    private fun saveUnreadLocked() {
        prefs.edit().putString("unread_json", gson.toJson(unread)).apply()
    }

    private fun saveReqsLocked() {
        prefs.edit().putString("reqs_json", gson.toJson(pendingRequests.values.toList())).apply()
    }

    private fun saveChatsLocked() {
        // 清理过量会话与单会话超长记录，控制 SharedPreferences 体积
        if (chats.size > 30) {
            val keys = chats.keys.toList().drop(30)
            keys.forEach { chats.remove(it) }
        }
        for (list in chats.values) {
            if (list.size > 80) {
                val sub = ArrayList(list.takeLast(80))
                list.clear()
                list.addAll(sub)
            }
        }
        prefs.edit().putString("chats_json", gson.toJson(chats)).apply()
        if (processedIds.size > 1200) {
            val iter = processedIds.iterator()
            repeat(200) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
        prefs.edit().putString("processed_ids", processedIds.joinToString(",")).apply()
    }

    private fun sweepPresence() {
        val now = System.currentTimeMillis()
        var changed = false
        val snapshot = synchronized(lock) { presence.toMap() }
        // 超过 70 秒没有心跳视为离线（不删除记录，保留 lastSeen）
        synchronized(lock) {
            for ((uid, entry) in snapshot) {
                if (!entry.second && now - entry.first > 70_000) {
                    presence[uid] = Triple(entry.first, true, entry.third)
                    changed = true
                }
            }
        }
        if (changed) notifyFriends()

        // 队伍成员超时清理离线标记
        var partyChanged = false
        for ((uid, m) in partyMembers.toMap()) {
            val online = now - m.ts < 70_000
            if (online != m.online) {
                partyMembers[uid] = m.copy(online = online)
                partyChanged = true
            }
        }
        if (partyChanged) notifyParty()
    }

    fun isOnline(uid: String): Boolean {
        val p = presence[uid] ?: return false
        return !p.second && System.currentTimeMillis() - p.first < 70_000
    }

    fun lastSeenTs(uid: String): Long = presence[uid]?.first ?: 0L

    fun friendMc(uid: String): String = presence[uid]?.third ?: ""

    fun displayName(uid: String): String = synchronized(lock) {
        friends[uid]?.name ?: knownNames[uid] ?: uid
    }

    fun snapshotFriends(): List<Friend> = synchronized(lock) { friends.values.map { it.copy() } }

    fun friendById(uid: String): Friend? = synchronized(lock) { friends[uid]?.copy() }

    fun unreadFor(uid: String): Int = synchronized(lock) { unread[uid] ?: 0 }

    fun pendingRequestsSnapshot(): List<PendingReq> = synchronized(lock) {
        pendingRequests.values.toList()
    }

    fun pendingCount(): Int = synchronized(lock) { pendingRequests.size }

    fun chatSnapshot(peerUid: String): List<ChatMsg> = synchronized(lock) {
        chats[peerUid]?.toList() ?: emptyList()
    }

    fun partyMessagesSnapshot(): List<ChatMsg> = synchronized(lock) {
        ArrayList(partyMessages)
    }

    fun totalUnread(): Int = synchronized(lock) {
        unread.values.sum() + pendingRequests.size
    }

    fun formatMyCode(): String = formatFriendCode(myUid)

    fun setMyName(newName: String) {
        val clean = newName.trim().take(20)
        if (clean.isEmpty()) return
        synchronized(lock) {
            myName = clean
            prefs.edit().putString("my_name", clean).apply()
        }
        if (mqttConnected) publishPresence()
        notifyFriends()
    }

    // ---------------- 好友申请与回执 ----------------

    fun requestAddFriend(rawCode: String, onResult: (Boolean, String) -> Unit) {
        val code = normalizeCode(rawCode)
        when {
            code.length !in 6..10 || !code.all { it.isLetterOrDigit() } -> {
                postOnMain { onResult(false, "好友码格式不正确（应为 8 位字母数字）") }
            }
            code == myUid -> postOnMain { onResult(false, "不能添加自己为好友哦") }
            synchronized(lock) { friends.containsKey(code) } -> {
                postOnMain { onResult(false, "对方已经在你的好友列表里啦") }
            }
            else -> {
                start()
                val msgId = newMsgId()
                val json = JsonObject().apply {
                    addProperty("type", "friend_req")
                    addProperty("msgId", msgId)
                    addProperty("from", myUid)
                    addProperty("name", myName)
                    addProperty("ts", System.currentTimeMillis())
                }
                mqtt?.publish("$ROOT/inbox/$code/$msgId", json.toString().toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true)
                postOnMain { onResult(true, "好友申请已发出，对方上线即可收到") }
            }
        }
    }

    fun respondFriendRequest(uid: String, accept: Boolean) {
        start()
        val req: PendingReq?
        synchronized(lock) {
            req = pendingRequests.remove(uid)
            saveReqsLocked()
            if (accept) {
                addFriendLocked(uid, req?.name ?: displayName(uid), stranger = false)
            }
        }
        val msgId = newMsgId()
        val json = JsonObject().apply {
            addProperty("type", "friend_ack")
            addProperty("msgId", msgId)
            addProperty("from", myUid)
            addProperty("name", myName)
            addProperty("accept", accept)
            addProperty("ts", System.currentTimeMillis())
        }
        mqtt?.publish("$ROOT/inbox/$uid/$msgId", json.toString().toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true)
        notifyRequests()
        notifyFriends()
    }

    fun removeFriend(uid: String) {
        synchronized(lock) {
            val f = friends[uid] ?: return
            if (f.stranger) {
                friends.remove(uid)
            } else {
                friends.remove(uid)
            }
            mqtt?.unsubscribe("$ROOT/pres/$uid")
            saveFriendsLocked()
        }
        notifyFriends()
    }

    private fun addFriendLocked(uid: String, name: String, stranger: Boolean) {
        val old = friends[uid]
        if (old != null) {
            if (name.isNotBlank() && name != uid) old.name = name
            if (!stranger) {
                // 已升级为正式好友
                friends[uid] = Friend(old.uid, old.name, old.addedAt, stranger = false)
            }
        } else {
            friends[uid] = Friend(uid, name.ifBlank { uid }, System.currentTimeMillis(), stranger)
        }
        knownNames[uid] = friends[uid]?.name ?: name
        mqtt?.subscribe("$ROOT/pres/$uid")
        // 主动向对方要一次最新资料（通过重新发 presence 或依靠心跳，心跳最多 20 秒内会同步昵称）
        saveFriendsLocked()
    }

    // ---------------- 私聊 ----------------

    fun getOrCreateChatPeer(uid: String): String {
        synchronized(lock) {
            if (!friends.containsKey(uid) && chats.containsKey(uid)) return uid
            if (!friends.containsKey(uid)) {
                addFriendLocked(uid, knownNames[uid] ?: uid, stranger = true)
            }
        }
        notifyFriends()
        return uid
    }

    fun sendPrivateText(peerUid: String, text: String) {
        val clean = text.trim().take(500)
        if (clean.isEmpty()) return
        sendChatItem(peerUid, clean, "text", "", "", "")
    }

    fun sendPrivateRoom(peerUid: String, roomCode: String) {
        val code = roomCode.trim()
        if (code.isEmpty()) return
        sendChatItem(peerUid, "分享了一个联机房间号：$code", "room", code, "", "")
    }

    private fun sendChatItem(peerUid: String, text: String, kind: String, room: String, pCode: String, pName: String) {
        start()
        val msg = ChatMsg(
            id = newMsgId(),
            from = myUid,
            name = myName,
            to = peerUid,
            text = text,
            kind = kind,
            room = room,
            partyCode = pCode,
            partyName = pName,
            ts = System.currentTimeMillis(),
            fromMe = true
        )
        synchronized(lock) {
            val list = chats.getOrPut(peerUid) { ArrayList() }
            list.add(msg)
            msgIndex[msg.id] = peerUid
            saveChatsLocked()
        }
        val json = JsonObject().apply {
            addProperty("type", "chat")
            addProperty("msgId", msg.id)
            addProperty("from", msg.from)
            addProperty("name", msg.name)
            addProperty("to", peerUid)
            addProperty("text", msg.text)
            addProperty("kind", msg.kind)
            addProperty("room", msg.room)
            addProperty("partyCode", msg.partyCode)
            addProperty("partyName", msg.partyName)
            addProperty("ts", msg.ts)
        }
        mqtt?.publish("$ROOT/inbox/$peerUid/${msg.id}", json.toString().toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true)
        notifyChat(peerUid)
        notifyFriends()
    }

    fun markRead(peerUid: String) {
        synchronized(lock) {
            if ((unread[peerUid] ?: 0) > 0) {
                unread.remove(peerUid)
                saveUnreadLocked()
            }
        }
        notifyUnread()
    }

    // ---------------- 组队 ----------------

    fun currentTerracottaRoom(): String = runCatching {
        val st = com.tungsten.fcl.terracotta.Terracotta.stateProperty().get()
        if (st is TerracottaState.HostOK) st.code ?: "" else ""
    }.getOrDefault("")

    fun createParty(customName: String = ""): String {
        start()
        val code = randomCode(6)
        val name = customName.trim().ifEmpty { "${myName}的队伍" }.take(24)
        joinPartyInternal(code, name, announce = true)
        return code
    }

    fun joinParty(codeRaw: String, nameHint: String = "") {
        val code = normalizeCode(codeRaw)
        if (code.length < 4) return
        start()
        joinPartyInternal(code, nameHint.ifBlank { "$code 组队" }.take(24), announce = true)
    }

    private fun joinPartyInternal(code: String, name: String, announce: Boolean) {
        synchronized(lock) {
            val previous = partyCode
            if (previous.isNotEmpty() && previous != code) {
                leavePartyInternal(notify = true)
            }
            partyCode = code
            partyName = name
            partyRoomCode = ""
            partyMembers.clear()
            partyMessages.clear()
            explicitPartyJoined = explicitPartyJoined || announce
            prefs.edit().putString("party_code", code).putString("party_name", name).apply()
            mqtt?.let { subscribePartyTopics(it, code) }
            if (mqttConnected) mqtt?.let { publishPartyPresence(it) }
            if (announce) {
                val sysMsg = ChatMsg(
                    id = newMsgId(), from = myUid, name = myName, to = code,
                    text = "$myName 加入了队伍", kind = "sys", ts = System.currentTimeMillis(), fromMe = false
                )
                partyMessages.add(sysMsg)
                publishPartyLive("party_sys", sysMsg.text, "")
            }
        }
        notifyParty()
    }

    private fun leavePartyInternal(notify: Boolean) {
        val oldCode = partyCode
        if (oldCode.isEmpty()) return
        if (mqttConnected) {
            // 清除 retained 成员卡（broker 会向订阅者广播空包，其他成员立即移除我）
            mqtt?.publish("$ROOT/party_in/$oldCode/$myUid", ByteArray(0), qos = 1, retain = true)
            publishPartyLive("party_sys", "$myName 离开了队伍", "")
        }
        mqtt?.unsubscribe("$ROOT/party/$oldCode")
        mqtt?.unsubscribe("$ROOT/party_room/$oldCode")
        mqtt?.unsubscribe("$ROOT/party_in/$oldCode/+")
        partyMembers.clear()
        partyMessages.clear()
        partyCode = ""
        partyName = ""
        partyRoomCode = ""
        explicitPartyJoined = false
        prefs.edit().remove("party_code").remove("party_name").apply()
    }

    fun leaveParty() {
        synchronized(lock) { leavePartyInternal(notify = true) }
        notifyParty()
    }

    private fun subscribePartyTopics(client: MiniMqtt, code: String) {
        client.subscribe("$ROOT/party/$code")
        client.subscribe("$ROOT/party_room/$code")
        client.subscribe("$ROOT/party_in/$code/+")
    }

    private fun publishPartyPresence(client: MiniMqtt) {
        if (partyCode.isEmpty()) return
        val json = JsonObject().apply {
            addProperty("uid", myUid)
            addProperty("name", myName)
            addProperty("ts", System.currentTimeMillis())
            addProperty("mc", currentMcVersion())
        }.toString().toByteArray(StandardCharsets.UTF_8)
        client.publish("$ROOT/party_in/$partyCode/$myUid", json, qos = 1, retain = true)
    }

    private fun publishPartyLive(type: String, text: String, room: String, msgId: String = newMsgId()) {
        if (partyCode.isEmpty()) return
        val json = JsonObject().apply {
            addProperty("type", type)
            addProperty("msgId", msgId)
            addProperty("from", myUid)
            addProperty("name", myName)
            addProperty("text", text)
            addProperty("room", room)
            addProperty("ts", System.currentTimeMillis())
        }
        mqtt?.publish("$ROOT/party/$partyCode", json.toString().toByteArray(StandardCharsets.UTF_8), qos = 1, retain = false)
    }

    fun sendPartyText(text: String) {
        val clean = text.trim().take(500)
        if (clean.isEmpty() || partyCode.isEmpty()) return
        start()
        val msgId = newMsgId()
        val msg = ChatMsg(
            id = msgId, from = myUid, name = myName, to = partyCode,
            text = clean, kind = "text", ts = System.currentTimeMillis(), fromMe = true
        )
        synchronized(lock) {
            partyMessages.add(msg)
            if (partyMessages.size > 200) partyMessages.removeAt(0)
        }
        publishPartyLive("party_msg", clean, "", msgId)
        notifyParty()
    }

    fun shareRoomToParty(roomCode: String) {
        val code = roomCode.trim()
        if (code.isEmpty() || partyCode.isEmpty()) return
        start()
        val msgId = newMsgId()
        val msg = ChatMsg(
            id = msgId, from = myUid, name = myName, to = partyCode,
            text = "$myName 分享了联机房间号", kind = "room", room = code,
            ts = System.currentTimeMillis(), fromMe = true
        )
        synchronized(lock) {
            partyMessages.add(msg)
            partyRoomCode = code
        }
        publishPartyLive("party_room_card", msg.text, code, msgId)
        val meta = JsonObject().apply {
            addProperty("room", code)
            addProperty("by", myUid)
            addProperty("name", myName)
            addProperty("ts", System.currentTimeMillis())
        }.toString().toByteArray(StandardCharsets.UTF_8)
        mqtt?.publish("$ROOT/party_room/$partyCode", meta, qos = 1, retain = true)
        notifyParty()
    }

    fun clearPartyRoom() {
        if (partyCode.isEmpty()) return
        partyRoomCode = ""
        mqtt?.publish("$ROOT/party_room/$partyCode", ByteArray(0), qos = 1, retain = true)
        notifyParty()
    }

    /** 拉好友进队伍：没队伍时自动先建队，再把带卡片邀请发到对方私聊 */
    fun inviteFriendToParty(friendUid: String) {
        if (partyCode.isEmpty()) createParty()
        // 附带当前已分享的联机房间号或本机正在开的房间号，方便对方直接进
        val room = partyRoomCode.ifEmpty { currentTerracottaRoom() }
        sendChatItem(
            friendUid,
            "$myName 邀请你加入组队「$partyName」",
            "party_card",
            room,
            partyCode,
            partyName
        )
    }

    fun shareRoomToFriend(friendUid: String, roomCode: String) {
        sendPrivateRoom(friendUid, roomCode)
    }

    // ---------------- 协议消息入口 ----------------

    private fun handleTopic(topic: String, payload: ByteArray) {
        if (!topic.startsWith("$ROOT/")) return
        val sub = topic.removePrefix("$ROOT/")

        when {
            sub.startsWith("pres/") -> {
                val uid = sub.removePrefix("pres/")
                if (uid == myUid) return
                if (payload.isEmpty()) return
                val obj = JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                val ts = obj.get("ts")?.asLong ?: System.currentTimeMillis()
                val off = obj.get("off")?.asBoolean ?: false
                val mc = obj.get("mc")?.asString ?: ""
                val name = obj.get("name")?.asString ?: ""
                presence[uid] = Triple(ts, off, mc)
                if (name.isNotBlank()) {
                    knownNames[uid] = name
                    synchronized(lock) {
                        friends[uid]?.let { f ->
                            if (f.name != name) {
                                f.name = name
                                saveFriendsLocked()
                            }
                        }
                    }
                }
                notifyFriends()
            }

            sub.startsWith("inbox/$myUid/") -> {
                if (payload.isEmpty()) return // 清除 retained 的回声
                val client = mqtt ?: return
                // 立刻清除服务端留存，无论是否已处理过
                client.publish("$topic", ByteArray(0), qos = 0, retain = true)
                val json = try {
                    JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                } catch (_: Throwable) {
                    return
                }
                val msgId = json.get("msgId")?.asString ?: ""
                if (msgId.isBlank()) return
                synchronized(lock) {
                    if (processedIds.contains(msgId)) return
                    processedIds.add(msgId)
                }
                handleInboxJson(json, msgId)
            }

            sub.startsWith("ack/$myUid") -> {
                if (payload.isEmpty()) return
                val obj = try {
                    JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                } catch (_: Throwable) {
                    return
                }
                val msgId = obj.get("msgId")?.asString ?: return
                val peer: String?
                synchronized(lock) {
                    peer = msgIndex[msgId]
                    if (peer != null) {
                        chats[peer]?.firstOrNull { it.id == msgId }?.let { it.delivered = true }
                        saveChatsLocked()
                    }
                }
                if (peer != null) notifyChat(peer)
            }

            sub.startsWith("party_room/") -> {
                val code = sub.removePrefix("party_room/")
                if (code != partyCode) return
                if (payload.isEmpty()) {
                    if (partyRoomCode.isNotEmpty()) {
                        partyRoomCode = ""
                        notifyParty()
                    }
                    return
                }
                val obj = try {
                    JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                } catch (_: Throwable) {
                    return
                }
                val room = obj.get("room")?.asString ?: ""
                val by = obj.get("by")?.asString ?: ""
                if (room.isNotBlank()) {
                    partyRoomCode = room
                    notifyParty()
                }
            }

            sub.startsWith("party_in/") -> {
                // 格式 party_in/<code>/<uid>
                val rest = sub.removePrefix("party_in/")
                val idx = rest.indexOf('/')
                if (idx <= 0) return
                val code = rest.substring(0, idx)
                val uid = rest.substring(idx + 1)
                if (code != partyCode || uid == myUid) return
                if (payload.isEmpty()) {
                    if (partyMembers.remove(uid) != null) notifyParty()
                    return
                }
                val obj = try {
                    JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                } catch (_: Throwable) {
                    return
                }
                val name = obj.get("name")?.asString ?: uid
                val ts = obj.get("ts")?.asLong ?: System.currentTimeMillis()
                val mc = obj.get("mc")?.asString ?: ""
                partyMembers[uid] = PartyMember(uid, name, ts, mc, System.currentTimeMillis() - ts < 70_000)
                notifyParty()
            }

            sub.startsWith("party/") -> {
                val code = sub.removePrefix("party/")
                if (code != partyCode) return
                if (payload.isEmpty()) return
                val obj = try {
                    JsonParser.parseString(String(payload, StandardCharsets.UTF_8)).asJsonObject
                } catch (_: Throwable) {
                    return
                }
                val from = obj.get("from")?.asString ?: return
                if (from == myUid) return
                val msgId = obj.get("msgId")?.asString ?: return
                val type = obj.get("type")?.asString ?: "party_msg"
                val text = obj.get("text")?.asString ?: ""
                val name = obj.get("name")?.asString ?: from
                val room = obj.get("room")?.asString ?: ""
                val msg = when (type) {
                    "party_msg" -> ChatMsg(msgId, from, name, code, text, "text", ts = System.currentTimeMillis(), fromMe = false)
                    "party_sys" -> ChatMsg(msgId, from, name, code, text, "sys", ts = System.currentTimeMillis(), fromMe = false)
                    "party_room_card" -> ChatMsg(msgId, from, name, code, text.ifEmpty { "分享了一个联机房间号" }, "room", room = room, ts = System.currentTimeMillis(), fromMe = false)
                    else -> return
                }
                synchronized(lock) {
                    if (processedIds.contains(msgId)) return
                    processedIds.add(msgId)
                    partyMessages.add(msg)
                    if (partyMessages.size > 200) partyMessages.removeAt(0)
                }
                notifyParty()
            }

            else -> Unit
        }
    }

    private fun handleInboxJson(json: JsonObject, msgId: String) {
        val type = json.get("type")?.asString ?: return
        val from = json.get("from")?.asString ?: return
        if (from == myUid) return
        val name = json.get("name")?.asString?.ifBlank { from } ?: from
        val ts = json.get("ts")?.asLong ?: System.currentTimeMillis()
        knownNames[from] = name

        when (type) {
            "friend_req" -> {
                val alreadyFriend: Boolean
                synchronized(lock) {
                    alreadyFriend = friends.containsKey(from) && friends[from]?.stranger == false
                    if (!alreadyFriend) {
                        pendingRequests[from] = PendingReq(from, name, ts)
                        saveReqsLocked()
                    }
                }
                if (alreadyFriend) {
                    // 幂等自愈：已是好友但对方又发申请，直接回同意，不再打扰本机用户
                    respondFriendRequestSilently(from, true)
                } else {
                    notifyRequests()
                    notifyUnread()
                    if (System.currentTimeMillis() - ts < 10 * 60_000) {
                        emitBanner("新的好友申请", "$name（${formatFriendCode(from)}）请求加你为好友，点击处理", "request", from)
                    }
                }
            }

            "friend_ack" -> {
                val accept = json.get("accept")?.asBoolean ?: false
                var addedNew = false
                synchronized(lock) {
                    if (accept) {
                        addedNew = !friends.containsKey(from) || friends[from]?.stranger == true
                        addFriendLocked(from, name, stranger = false)
                        // 同步互发申请场景下清理对方出现在自己待审批里的记录
                        pendingRequests.remove(from)
                        saveReqsLocked()
                    }
                }
                if (accept) {
                    notifyFriends()
                    if (addedNew) {
                        emitBanner("好友已添加", "你们已经成为好友，快去打个招呼吧", "sys", from)
                    }
                    notifyChat(from)
                } else {
                    emitBanner("好友申请未通过", "$name 拒绝了你的好友申请", "sys", from)
                }
                notifyRequests()
            }

            "chat" -> {
                val text = json.get("text")?.asString ?: ""
                val kind = json.get("kind")?.asString ?: "text"
                val room = json.get("room")?.asString ?: ""
                val pCode = json.get("partyCode")?.asString ?: ""
                val pName = json.get("partyName")?.asString ?: ""
                val peer = from
                val msg = ChatMsg(msgId, from, name, myUid, text, kind, room, pCode, pName, ts, fromMe = false)
                synchronized(lock) {
                    val isNewOrStranger = !friends.containsKey(from) || friends[from]?.stranger == true
                    addFriendLocked(from, name, stranger = isNewOrStranger)
                    val list = chats.getOrPut(peer) { ArrayList() }
                    list.add(msg)
                    msgIndex[msgId] = peer
                    unread[peer] = (unread[peer] ?: 0) + 1
                    saveChatsLocked()
                    saveUnreadLocked()
                }
                // 回非 retained 已送达回执
                val ack = JsonObject().apply {
                    addProperty("type", "ack")
                    addProperty("msgId", msgId)
                    addProperty("ts", System.currentTimeMillis())
                }
                mqtt?.publish("$ROOT/ack/$from", ack.toString().toByteArray(StandardCharsets.UTF_8), qos = 0, retain = false)
                notifyChat(peer)
                notifyFriends()
                notifyUnread()
                if (System.currentTimeMillis() - ts < 5 * 60_000) {
                    when (kind) {
                        "party_card" -> emitBanner("组队邀请", "$name 邀请你加入队伍「$pName」", "invite", peer, "$pCode|$room")
                        "room" -> emitBanner("$name 发来联机房间", "房间号：$room（点击查看并一键加入）", "room", peer, room)
                        else -> emitBanner("$name 发来消息", text.take(60), "chat", peer)
                    }
                }
            }
        }
    }

    private fun respondFriendRequestSilently(uid: String, accept: Boolean) {
        val msgId = newMsgId()
        val json = JsonObject().apply {
            addProperty("type", "friend_ack")
            addProperty("msgId", msgId)
            addProperty("from", myUid)
            addProperty("name", myName)
            addProperty("accept", accept)
            addProperty("ts", System.currentTimeMillis())
        }
        mqtt?.publish("$ROOT/inbox/$uid/$msgId", json.toString().toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true)
    }
}
