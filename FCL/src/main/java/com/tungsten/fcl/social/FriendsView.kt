package com.tungsten.fcl.social

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tungsten.fcl.R
import com.tungsten.fcl.social.FriendManager.ChatMsg
import com.tungsten.fcl.social.FriendManager.Friend
import com.tungsten.fcl.social.FriendManager.PartyMember
import com.tungsten.fcl.social.FriendManager.PendingReq
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 好友与组队面板：既作为主界面覆盖层嵌入，也作为游戏内 FriendsDialog 内容视图复用。
 */
class FriendsView(
    context: Context,
    private val hostActivity: com.tungsten.fcllibrary.component.FCLActivity,
    private val onClose: () -> Unit
) : LinearLayout(context), FriendManager.Callback {

    private val fm = FriendManager.getInstance(context)
    private val density = resources.displayMetrics.density

    private var currentTab = "private" // private / party / requests
    private var currentPeerUid = ""

    private val friendsAdapter = SimpleListAdapter(TYPE_FRIENDS)
    private val requestsAdapter = SimpleListAdapter(TYPE_REQUESTS)
    private val chatAdapter = SimpleListAdapter(TYPE_MESSAGES)
    private val membersAdapter = SimpleListAdapter(TYPE_MEMBERS)

    private val visibleList = ArrayList<Friend>()
    private val visibleRequests = ArrayList<PendingReq>()
    private val visibleMessages = ArrayList<ChatMsg>()
    private val visibleMembers = ArrayList<PartyMember>()

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    companion object {
        private const val TYPE_FRIENDS = 0
        private const val TYPE_REQUESTS = 1
        private const val TYPE_MESSAGES = 2
        private const val TYPE_MEMBERS = 3

        @Volatile
        private var visibleRef: WeakReference<FriendsView>? = null

        @JvmStatic
        fun currentlyVisibleInstance(): FriendsView? {
            val v = visibleRef?.get()
            return if (v != null && v.isShown) v else null
        }

        private val AVATAR_COLORS = intArrayOf(
            Color.parseColor("#7C4DFF"), Color.parseColor("#4F46E5"),
            Color.parseColor("#0EA5E9"), Color.parseColor("#10B981"),
            Color.parseColor("#D946EF"), Color.parseColor("#F59E0B")
        )
    }

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        LayoutInflater.from(context).inflate(R.layout.view_friends_panel, this, true)

        findViewById<RecyclerView>(R.id.friends_list).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = friendsAdapter
        }
        findViewById<RecyclerView>(R.id.requests_list).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = requestsAdapter
        }
        findViewById<RecyclerView>(R.id.party_members_list).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = membersAdapter
        }
        findViewById<RecyclerView>(R.id.chat_recycler).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = chatAdapter
        }

        findViewById<View>(R.id.close_panel).setOnClickListener { onClose() }
        findViewById<View>(R.id.copy_code_btn).setOnClickListener {
            copyText(fm.formatMyCode(), "好友码已复制，发给好友让他添加你吧")
        }
        findViewById<View>(R.id.my_code_text).setOnClickListener {
            copyText(fm.formatMyCode(), "好友码已复制")
        }
        findViewById<View>(R.id.edit_name_btn).setOnClickListener { showEditNameDialog() }

        findViewById<View>(R.id.tab_private).setOnClickListener { switchTab("private") }
        findViewById<View>(R.id.tab_party).setOnClickListener { switchTab("party") }
        findViewById<View>(R.id.tab_requests).setOnClickListener { switchTab("requests") }

        findViewById<View>(R.id.add_friend_btn).setOnClickListener {
            val input = findViewById<EditText>(R.id.add_friend_input)
            val code = input.text.toString()
            fm.requestAddFriend(code) { ok, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                if (ok) input.setText("")
            }
        }

        findViewById<View>(R.id.create_party_btn).setOnClickListener {
            fm.createParty()
            Toast.makeText(context, "队伍已创建，点「邀请好友」即可拉好友进队", Toast.LENGTH_SHORT).show()
            refreshParty()
            refreshChat()
        }
        findViewById<View>(R.id.join_party_btn).setOnClickListener {
            val input = findViewById<EditText>(R.id.join_party_input)
            val code = FriendManager.normalizeCode(input.text.toString())
            if (code.length < 4) {
                Toast.makeText(context, "请输入正确的队伍码", Toast.LENGTH_SHORT).show()
            } else {
                fm.joinParty(code)
                input.setText("")
                refreshParty()
                refreshChat()
            }
        }
        findViewById<View>(R.id.copy_party_code_btn).setOnClickListener {
            if (fm.partyCode.isNotEmpty()) copyText(fm.partyCode, "队伍码已复制")
        }
        findViewById<View>(R.id.leave_party_btn).setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("退出队伍")
                .setMessage("确定退出当前队伍吗？退出后收不到该队伍的群聊消息。")
                .setPositiveButton("退出") { _, _ -> fm.leaveParty(); refreshParty(); refreshChat() }
                .setNegativeButton("取消", null)
                .show()
        }
        findViewById<View>(R.id.join_party_room_btn).setOnClickListener {
            if (fm.partyRoomCode.isNotEmpty()) QuickRoomLauncher.open(hostActivity, fm.partyRoomCode)
            else Toast.makeText(context, "队伍里还没有人分享联机房间号", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.share_party_room_btn).setOnClickListener { shareRoomAction() }
        findViewById<View>(R.id.party_open_multi_btn).setOnClickListener {
            QuickRoomLauncher.open(hostActivity, null)
        }

        findViewById<View>(R.id.send_msg_btn).setOnClickListener { sendCurrentInput() }
        findViewById<View>(R.id.send_room_btn).setOnClickListener { shareRoomAction() }

        findViewById<View>(R.id.invite_party_btn).setOnClickListener {
            when (currentTab) {
                "private" -> {
                    if (currentPeerUid.isEmpty()) {
                        Toast.makeText(context, "先选择一位好友再拉组队", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val hadParty = fm.partyCode.isNotEmpty()
                    fm.inviteFriendToParty(currentPeerUid)
                    val name = fm.displayName(currentPeerUid)
                    Toast.makeText(
                        context,
                        (if (hadParty) "已邀请 $name 加入队伍" else "已为你创建队伍并邀请 $name 加入") + "（对方接受后自动进队）",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshPartyHeaderOnly()
                }
                "party" -> {
                    if (fm.partyCode.isEmpty()) {
                        fm.createParty()
                        refreshParty()
                        refreshChat()
                        Toast.makeText(context, "队伍已创建，再点一次「邀请好友」即可拉人", Toast.LENGTH_SHORT).show()
                    } else {
                        showFriendPickerDialog()
                    }
                }
                "requests" -> {
                    fm.createParty()
                    switchTab("party")
                }
            }
        }

        findViewById<View>(R.id.friend_action_btn).setOnClickListener {
            val f = fm.friendById(currentPeerUid) ?: return@setOnClickListener
            AlertDialog.Builder(context)
                .setTitle("移出好友")
                .setMessage("确定将 ${f.name} 移出好友列表吗？历史聊天记录仍会保留。")
                .setPositiveButton("移除") { _, _ ->
                    fm.removeFriend(f.uid)
                    if (currentPeerUid == f.uid) currentPeerUid = ""
                    refreshFriends()
                    refreshChat()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        findViewById<View>(R.id.add_back_friend_btn).setOnClickListener {
            if (currentPeerUid.isEmpty()) return@setOnClickListener
            fm.requestAddFriend(currentPeerUid) { _, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }

        // 软键盘遮挡时整体抬高底部（兼容沉浸式窗口下 adjustResize 不生效的情况）
        val rootListener = ViewTreeObserver.OnGlobalLayoutListener {
            val rect = Rect()
            getWindowVisibleDisplayFrame(rect)
            val overlap = (bottom - rect.bottom).coerceAtLeast(0)
            if (paddingBottom != overlap) setPadding(0, 0, 0, overlap)
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                viewTreeObserver.addOnGlobalLayoutListener(rootListener)
            }

            override fun onViewDetachedFromWindow(v: View) {
                viewTreeObserver.removeOnGlobalLayoutListener(rootListener)
            }
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SocialNotifier.init(context)
        fm.start()
        fm.addCallback(this)
        visibleRef = WeakReference(this)
        refreshAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        fm.removeCallback(this)
        if (visibleRef?.get() === this) visibleRef = null
    }

    fun isViewingChat(peerUid: String): Boolean =
        isShown && currentTab == "private" && currentPeerUid == peerUid

    fun isViewingParty(): Boolean = isShown && currentTab == "party"

    fun isViewingRequests(): Boolean = isShown && currentTab == "requests"

    /** 外部跳转：peer 非空时直接打开对应好友私聊；tab 可指定 party / requests */
    fun navigateTo(peerUid: String, tab: String = "private") {
        if (tab == "party" || tab == "requests") {
            switchTab(tab)
        } else if (peerUid.isNotEmpty()) {
            switchTab("private")
            currentPeerUid = peerUid
            fm.getOrCreateChatPeer(peerUid)
            fm.markRead(peerUid)
            refreshAll()
        } else {
            switchTab("private")
        }
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        updateTabStyles()
        refreshAll()
    }

    private fun updateTabStyles() {
        styleTab(findViewById(R.id.tab_private), currentTab == "private")
        styleTab(findViewById(R.id.tab_party), currentTab == "party")
        styleTab(findViewById(R.id.tab_requests), currentTab == "requests")
        findViewById<View>(R.id.private_list_container).visibility = if (currentTab == "private") VISIBLE else GONE
        findViewById<View>(R.id.party_side_container).visibility = if (currentTab == "party") VISIBLE else GONE
        findViewById<View>(R.id.requests_container).visibility = if (currentTab == "requests") VISIBLE else GONE
    }

    private fun styleTab(tv: TextView, selected: Boolean) {
        tv.setBackgroundResource(if (selected) R.drawable.bg_social_tab_selected else R.drawable.bg_social_btn_ghost)
        tv.setTextColor(if (selected) Color.WHITE else Color.parseColor("#E0D7FF"))
        tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    fun refreshAll() {
        refreshMyProfile()
        refreshConnection()
        refreshTabBadgeLabels()
        updateTabStyles()
        refreshFriends()
        refreshRequests()
        refreshParty()
        refreshChat()
    }

    private fun refreshMyProfile() {
        findViewById<TextView>(R.id.my_avatar).apply {
            text = fm.myName.firstOrNull()?.toString() ?: "玩"
            background = roundedBg(avatarColor(fm.myUid), 10f)
        }
        findViewById<TextView>(R.id.my_name_text).text = fm.myName
        findViewById<TextView>(R.id.my_code_text).text = "好友码：${fm.formatMyCode()}"
    }

    private fun refreshConnection() {
        val connected = fm.mqttConnected
        findViewById<View>(R.id.conn_dot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (connected) "#34D399" else "#FBBF24"))
        }
        findViewById<TextView>(R.id.conn_status).text = if (connected) {
            context.getString(R.string.friends_conn_online)
        } else {
            context.getString(R.string.friends_conn_connecting)
        }
    }

    private fun refreshTabBadgeLabels() {
        val reqCount = fm.pendingCount()
        findViewById<TextView>(R.id.tab_requests).text =
            if (reqCount > 0) "申请($reqCount)" else context.getString(R.string.friends_tab_requests)
    }

    private fun refreshFriends() {
        visibleList.clear()
        visibleList.addAll(fm.snapshotFriends().sortedWith(
            compareByDescending<Friend> { fm.isOnline(it.uid) }
                .thenByDescending { fm.unreadFor(it.uid) }
                .thenBy { it.name }
        ))
        friendsAdapter.notifyDataSetChanged()
        if (currentPeerUid.isNotEmpty()) refreshChatHeader()
    }

    private fun refreshRequests() {
        visibleRequests.clear()
        visibleRequests.addAll(fm.pendingRequestsSnapshot().sortedByDescending { it.ts })
        requestsAdapter.notifyDataSetChanged()
        findViewById<TextView>(R.id.requests_empty).visibility = if (visibleRequests.isEmpty()) VISIBLE else GONE
        refreshTabBadgeLabels()
    }

    private fun refreshParty() {
        val hasParty = fm.partyCode.isNotEmpty()
        findViewById<View>(R.id.no_party_view).visibility = if (!hasParty) VISIBLE else GONE
        findViewById<View>(R.id.in_party_view).visibility = if (hasParty) VISIBLE else GONE
        if (hasParty) {
            findViewById<TextView>(R.id.party_title).text = fm.partyName
            findViewById<TextView>(R.id.party_code_text).text = "队伍码：${fm.partyCode}"
            findViewById<TextView>(R.id.party_room_text).text =
                if (fm.partyRoomCode.isNotEmpty()) "当前联机房间号：${fm.partyRoomCode}" else "暂无房间号（可点「发房间号」共享）"

            val allMembers = ArrayList<PartyMember>()
            allMembers.add(PartyMember(fm.myUid, fm.myName, System.currentTimeMillis(), "", true))
            allMembers.addAll(fm.partyMembers.values.filter { it.uid != fm.myUid })
            val onlineCount = allMembers.count { it.online || it.uid == fm.myUid }
            findViewById<TextView>(R.id.party_members_title).text = "队伍成员（在线 $onlineCount / 共 ${allMembers.size}）"
            allMembers.sortWith(compareByDescending<PartyMember> { it.uid == fm.myUid }.thenByDescending { it.online }.thenBy { it.name })
            visibleMembers.clear()
            visibleMembers.addAll(allMembers)
            membersAdapter.notifyDataSetChanged()
        } else {
            visibleMembers.clear()
            membersAdapter.notifyDataSetChanged()
        }
        refreshPartyHeaderOnly()
    }

    private fun refreshPartyHeaderOnly() {
        if (currentTab == "party") refreshChatHeader()
    }

    private fun refreshChat() {
        val list: List<ChatMsg> = when {
            currentTab == "party" -> fm.partyMessagesSnapshot()
            currentPeerUid.isNotEmpty() -> fm.chatSnapshot(currentPeerUid)
            else -> emptyList()
        }
        visibleMessages.clear()
        visibleMessages.addAll(list)
        chatAdapter.notifyDataSetChanged()

        val hasChat = (currentTab == "party" && fm.partyCode.isNotEmpty()) ||
                (currentTab == "private" && currentPeerUid.isNotEmpty())
        findViewById<View>(R.id.chat_empty).visibility = if (!hasChat) VISIBLE else GONE
        findViewById<View>(R.id.chat_input_bar).alpha = if (hasChat) 1f else 0.45f
        findViewById<View>(R.id.send_msg_btn).isEnabled = hasChat
        findViewById<EditText>(R.id.chat_input).isEnabled = hasChat

        if (hasChat && visibleMessages.isNotEmpty()) {
            findViewById<RecyclerView>(R.id.chat_recycler).post {
                if (visibleMessages.isNotEmpty()) {
                    findViewById<RecyclerView>(R.id.chat_recycler).scrollToPosition(visibleMessages.size - 1)
                }
            }
        }
        refreshChatHeader()
    }

    private fun refreshChatHeader() {
        val title = findViewById<TextView>(R.id.chat_title)
        val sub = findViewById<TextView>(R.id.chat_sub)
        val addBack = findViewById<View>(R.id.add_back_friend_btn)
        val removeBtn = findViewById<View>(R.id.friend_action_btn)
        val inviteBtn = findViewById<TextView>(R.id.invite_party_btn)

        when (currentTab) {
            "private" -> {
                inviteBtn.text = context.getString(R.string.friends_invite_party)
                if (currentPeerUid.isEmpty()) {
                    title.text = "私聊"
                    sub.text = "选择左侧好友聊天，或点「拉组队」邀请开黑"
                    addBack.visibility = GONE
                    removeBtn.visibility = GONE
                } else {
                    val f = fm.friendById(currentPeerUid)
                    val name = f?.name ?: fm.displayName(currentPeerUid)
                    title.text = name
                    val online = fm.isOnline(currentPeerUid)
                    val mc = fm.friendMc(currentPeerUid)
                    sub.text = if (online) {
                        "● 在线" + if (mc.isNotBlank()) " · $mc" else ""
                    } else {
                        val last = fm.lastSeenTs(currentPeerUid)
                        if (last > 0) "○ 离线 · 最近活跃 ${timeFormat.format(Date(last))}" else "○ 离线"
                    }
                    addBack.visibility = if (f == null || f.stranger) VISIBLE else GONE
                    removeBtn.visibility = if (f != null && !f.stranger) VISIBLE else GONE
                }
            }
            "party" -> {
                inviteBtn.text = if (fm.partyCode.isNotEmpty()) "邀请好友" else "创建队伍"
                addBack.visibility = GONE
                removeBtn.visibility = GONE
                if (fm.partyCode.isEmpty()) {
                    title.text = "队伍群聊"
                    sub.text = "创建队伍后可通过好友邀请一起组队开黑"
                } else {
                    title.text = "${fm.partyName}（${fm.partyCode}）"
                    sub.text = if (fm.partyRoomCode.isNotEmpty()) "当前联机房间号：${fm.partyRoomCode}" else "队伍群聊 · 点「发房间号」共享联机房间"
                }
            }
            "requests" -> {
                title.text = "好友申请"
                sub.text = "处理其他玩家发来的好友申请"
                inviteBtn.text = "去建队"
                addBack.visibility = GONE
                removeBtn.visibility = GONE
            }
        }
    }

    private fun sendCurrentInput() {
        val input = findViewById<EditText>(R.id.chat_input)
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (currentTab == "party") {
            if (fm.partyCode.isEmpty()) {
                Toast.makeText(context, "先创建或加入队伍", Toast.LENGTH_SHORT).show()
                return
            }
            fm.sendPartyText(text)
            input.setText("")
            refreshChat()
        } else if (currentPeerUid.isNotEmpty()) {
            fm.sendPrivateText(currentPeerUid, text)
            input.setText("")
            fm.markRead(currentPeerUid)
            refreshChat()
        }
    }

    private fun shareRoomAction() {
        val room = fm.currentTerracottaRoom()
        if (room.isNotEmpty()) {
            if (currentTab == "party") {
                if (fm.partyCode.isEmpty()) {
                    Toast.makeText(context, "先创建或加入队伍", Toast.LENGTH_SHORT).show()
                    return
                }
                fm.shareRoomToParty(room)
                Toast.makeText(context, "已把联机房间号发到队伍群聊", Toast.LENGTH_SHORT).show()
            } else if (currentPeerUid.isNotEmpty()) {
                fm.sendPrivateRoom(currentPeerUid, room)
                Toast.makeText(context, "已把联机房间号发给对方", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "先选择要发给哪位好友", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val input = EditText(context).apply {
            hint = "输入联机邀请码/房间号"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#88CFC3F0"))
            background = resources.getDrawable(R.drawable.bg_social_input, context.theme)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val wrap = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(context)
            .setTitle("发送联机房间号")
            .setMessage("你当前还没有开启联机房间。可直接粘贴房主给的房间号发给对方，或点「去开房间」自己开房后再分享。")
            .setView(wrap)
            .setPositiveButton("发送房间号") { _, _ ->
                val code = input.text.toString().trim()
                if (code.isEmpty()) {
                    Toast.makeText(context, "房间号不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (currentTab == "party") {
                    if (fm.partyCode.isEmpty()) fm.createParty()
                    fm.shareRoomToParty(code)
                } else if (currentPeerUid.isNotEmpty()) {
                    fm.sendPrivateRoom(currentPeerUid, code)
                } else {
                    Toast.makeText(context, "请先选择好友", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("去开房间") { _, _ -> QuickRoomLauncher.open(hostActivity, null) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditNameDialog() {
        val input = EditText(context).apply {
            setText(fm.myName)
            setSelection(text.length)
            setTextColor(Color.WHITE)
            background = resources.getDrawable(R.drawable.bg_social_input, context.theme)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val wrap = LinearLayout(context).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(context)
            .setTitle("修改好友昵称")
            .setMessage("好友列表里显示的名字（默认取当前 MC 角色名）")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    fm.setMyName(name)
                    refreshMyProfile()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showFriendPickerDialog() {
        val list = fm.snapshotFriends().filter { !it.stranger }
        if (list.isEmpty()) {
            Toast.makeText(context, "还没有正式好友，先去「私聊」页添加好友吧", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { "${it.name}（${if (fm.isOnline(it.uid)) "在线" else "离线"}）" }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("拉哪位好友进队伍？")
            .setItems(labels) { _, which ->
                val target = list[which]
                fm.inviteFriendToParty(target.uid)
                Toast.makeText(context, "已向 ${target.name} 发出组队邀请", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copyText(text: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("gunmu_social", text))
        Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    private fun avatarColor(uid: String): Int =
        AVATAR_COLORS[(uid.hashCode() and Int.MAX_VALUE) % AVATAR_COLORS.length]

    // ---------------- FriendManager 回调 ----------------

    override fun onConnectionChanged(connected: Boolean) = refreshConnection()

    override fun onFriendsChanged() {
        refreshFriends()
        refreshChatHeader()
    }

    override fun onRequestsChanged() {
        refreshRequests()
        refreshTabBadgeLabels()
    }

    override fun onChatChanged(peerUid: String) {
        if (currentTab == "private" && peerUid == currentPeerUid && isShown) {
            fm.markRead(peerUid)
        }
        refreshFriends()
        refreshChat()
    }

    override fun onPartyChanged() {
        refreshParty()
        if (currentTab == "party") refreshChat()
    }

    override fun onUnreadChanged() = refreshFriends()

    // ---------------- RecyclerView 渲染 ----------------

    private inner class SimpleListAdapter(private val adapterType: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemCount(): Int = when (adapterType) {
            TYPE_FRIENDS -> visibleList.size
            TYPE_REQUESTS -> visibleRequests.size
            TYPE_MESSAGES -> visibleMessages.size
            TYPE_MEMBERS -> visibleMembers.size
            else -> 0
        }

        override fun getItemViewType(position: Int): Int = adapterType

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val layout = when (viewType) {
                TYPE_FRIENDS -> R.layout.item_friend_row
                TYPE_REQUESTS -> R.layout.item_request_row
                TYPE_MESSAGES -> R.layout.item_chat_msg
                else -> R.layout.item_friend_row
            }
            val view = LayoutInflater.from(context).inflate(layout, parent, false)
            return object : RecyclerView.ViewHolder(view) {}
        }

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val view = holder.itemView
            when (adapterType) {
                TYPE_FRIENDS -> if (position < visibleList.size) bindFriendRow(view, visibleList[position])
                TYPE_REQUESTS -> if (position < visibleRequests.size) bindRequestRow(view, visibleRequests[position])
                TYPE_MESSAGES -> if (position < visibleMessages.size) bindMessageRow(view, visibleMessages[position])
                TYPE_MEMBERS -> if (position < visibleMembers.size) bindMemberRow(view, visibleMembers[position])
            }
        }
    }

    private fun bindFriendRow(view: View, f: Friend) {
        val avatar = view.findViewById<TextView>(R.id.avatar)
        avatar.text = f.name.firstOrNull()?.toString() ?: "友"
        avatar.background = roundedBg(avatarColor(f.uid), 9f)
        view.findViewById<TextView>(R.id.name).text = f.name

        val online = fm.isOnline(f.uid)
        val mc = fm.friendMc(f.uid)
        view.findViewById<TextView>(R.id.sub).text = buildString {
            append(if (online) "在线" else "离线")
            if (f.stranger) append(" · 未加好友")
            if (mc.isNotBlank()) append(" · $mc")
        }

        view.findViewById<View>(R.id.online_dot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (online) "#34D399" else "#555E7088"))
        }
        val badge = view.findViewById<TextView>(R.id.unread_badge)
        val count = fm.unreadFor(f.uid)
        if (count > 0) {
            badge.visibility = VISIBLE
            badge.text = if (count > 99) "99+" else count.toString()
        } else badge.visibility = GONE

        val selected = currentTab == "private" && currentPeerUid == f.uid
        view.setBackgroundResource(if (selected) R.drawable.bg_social_tab_selected else R.drawable.bg_social_btn_ghost)
        view.setOnClickListener {
            currentTab = "private"
            currentPeerUid = f.uid
            fm.markRead(f.uid)
            updateTabStyles()
            refreshFriends()
            refreshChat()
        }
    }

    private fun bindRequestRow(view: View, r: PendingReq) {
        view.findViewById<TextView>(R.id.name).text = r.name
        view.findViewById<TextView>(R.id.code).text = "好友码：${FriendManager.formatFriendCode(r.uid)}"
        view.findViewById<View>(R.id.accept_btn).setOnClickListener {
            fm.respondFriendRequest(r.uid, true)
            Toast.makeText(context, "已添加 ${r.name} 为好友", Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.reject_btn).setOnClickListener {
            fm.respondFriendRequest(r.uid, false)
        }
    }

    private fun bindMemberRow(view: View, m: PartyMember) {
        val isMe = m.uid == fm.myUid
        val avatar = view.findViewById<TextView>(R.id.avatar)
        avatar.text = m.name.firstOrNull()?.toString() ?: "队"
        avatar.background = roundedBg(avatarColor(m.uid), 9f)
        view.findViewById<TextView>(R.id.name).text = if (isMe) "${m.name}（我）" else m.name
        view.findViewById<TextView>(R.id.sub).text =
            (if (m.online || isMe) "在线" else "离开") + if (m.mc.isNotBlank()) " · ${m.mc}" else ""
        view.findViewById<View>(R.id.online_dot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (m.online || isMe) "#34D399" else "#555E7088"))
        }
        view.findViewById<View>(R.id.unread_badge).visibility = GONE
        view.setBackgroundResource(R.drawable.bg_social_btn_ghost)
        view.setOnClickListener {
            if (isMe) return@setOnClickListener
            fm.getOrCreateChatPeer(m.uid)
            currentTab = "private"
            currentPeerUid = m.uid
            fm.markRead(m.uid)
            updateTabStyles()
            refreshFriends()
            refreshChat()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun bindMessageRow(view: View, msg: ChatMsg) {
        val root = view.findViewById<LinearLayout>(R.id.msg_root)
        val sender = view.findViewById<TextView>(R.id.sender_name)
        val bubble = view.findViewById<LinearLayout>(R.id.bubble_box)
        val text = view.findViewById<TextView>(R.id.chat_text)
        val cardBox = view.findViewById<View>(R.id.card_box)
        val cardTitle = view.findViewById<TextView>(R.id.card_title)
        val cardBody = view.findViewById<TextView>(R.id.card_body)
        val primary = view.findViewById<TextView>(R.id.card_primary_btn)
        val secondary = view.findViewById<TextView>(R.id.card_secondary_btn)
        val delivered = view.findViewById<TextView>(R.id.delivered_text)

        if (msg.kind == "sys") {
            root.gravity = Gravity.CENTER_HORIZONTAL
            sender.visibility = GONE
            delivered.visibility = GONE
            bubble.background = roundedBg(Color.parseColor("#552C2445"), 12f)
            text.text = msg.text
            text.textSize = 11f
            text.setTextColor(Color.parseColor("#CFC4EE"))
            text.gravity = Gravity.CENTER
            cardBox.visibility = GONE
            return
        }

        text.textSize = 13f
        text.setTextColor(Color.WHITE)
        text.setMaxWidth((resources.displayMetrics.widthPixels * 0.36).toInt())
        root.gravity = if (msg.fromMe) Gravity.END else Gravity.START
        bubble.background = roundedBg(
            Color.parseColor(if (msg.fromMe) "#FF7C4DFF" else "#FF2C2445"),
            14f
        )

        if (currentTab == "party" || !msg.fromMe) {
            sender.visibility = VISIBLE
            sender.text = msg.name
        } else {
            sender.visibility = GONE
        }

        if (msg.fromMe) {
            delivered.visibility = VISIBLE
            delivered.text = if (currentTab == "party") "" else (if (msg.delivered) "已送达" else "已发送")
            val lp = delivered.layoutParams as? LayoutParams
            if (lp != null) {
                lp.gravity = Gravity.END
                delivered.layoutParams = lp
            }
        } else {
            delivered.visibility = GONE
        }

        text.text = msg.text
        when (msg.kind) {
            "room" -> {
                cardBox.visibility = VISIBLE
                cardTitle.text = "联机房间号卡片"
                cardBody.text = "房间号：${msg.room}"
                primary.text = "一键加入联机"
                secondary.text = "复制"
                primary.setOnClickListener { QuickRoomLauncher.open(hostActivity, msg.room) }
                secondary.setOnClickListener { copyText(msg.room, "联机房间号已复制") }
            }
            "party_card" -> {
                cardBox.visibility = VISIBLE
                cardTitle.text = "组队邀请卡片"
                cardBody.text = "队伍码：${msg.partyCode}" +
                        (if (msg.room.isNotEmpty()) "\n联机房间号：${msg.room}" else "")
                if (msg.fromMe) {
                    primary.text = "查看我的队伍"
                    primary.setOnClickListener { switchTab("party") }
                } else {
                    primary.text = if (msg.room.isNotEmpty()) "进队伍并进房" else "加入队伍"
                    primary.setOnClickListener {
                        fm.joinParty(msg.partyCode, msg.partyName)
                        if (msg.room.isNotEmpty()) {
                            QuickRoomLauncher.open(hostActivity, msg.room)
                        } else {
                            switchTab("party")
                            Toast.makeText(context, "已加入队伍，去群聊打个招呼吧", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                secondary.text = "复制队伍码"
                secondary.setOnClickListener { copyText(msg.partyCode, "队伍码已复制") }
            }
            else -> cardBox.visibility = GONE
        }
    }
}
