package com.tungsten.fcl.ui.download.version;

import android.content.Context;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.tungsten.fcl.R;
import com.tungsten.fcl.ui.UIManager;
import com.tungsten.fclcore.download.ComponentRemoteVersion;
import com.tungsten.fclcore.game.GameComponentType;
import com.tungsten.fclcore.task.Task;
import com.tungsten.fclcore.util.versioning.GameVersionNumber;
import com.tungsten.fcllibrary.component.ui.FCLPage;
import com.tungsten.fcllibrary.component.ui.PageFlows;
import com.tungsten.fcllibrary.component.view.FCLCheckBox;
import com.tungsten.fcllibrary.component.view.FCLEditText;
import com.tungsten.fcllibrary.component.view.FCLImageButton;
import com.tungsten.fcllibrary.component.view.FCLProgressBar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 游戏版本安装页：只渲染 {@link DownloadListViewModel} 的清单状态并触发加载。
 * 清单数据与加载状态挂 Activity 级 ViewModel，页面随 ViewPager 回收重建时直接恢复，
 * 不重新网络拉取（刷新按钮才是显式 force 通道）。
 */
public class VersionInstallPage extends FCLPage implements View.OnClickListener, CompoundButton.OnCheckedChangeListener {

    private static final String VM_KEY = "download_list_game";

    private FCLCheckBox checkRelease;
    private FCLCheckBox checkSnapShot;
    private FCLCheckBox checkOld;
    private FCLCheckBox checkAprilFools;
    private FCLImageButton refresh;
    private FCLImageButton failedRefresh;
    private FCLProgressBar progressBar;
    private RecyclerView recyclerView;
    private FCLEditText search;
    private LinearLayout statusPanel;
    private ProgressBar statusProgress;
    private TextView statusText;
    private android.view.View statusRetry;
    private boolean statusRetryResetsFilter = false;

    private RemoteVersionListAdapter.OnRemoteVersionSelectListener listener;
    private RemoteVersionListAdapter adapter;
    private DownloadListViewModel viewModel;

    /** 最近一次 Loaded 的全量清单（未按复选框/搜索过滤），过滤重算的数据源 */
    private List<ComponentRemoteVersion> versions = Collections.emptyList();

    public VersionInstallPage(Context context, int id) {
        super(context, id, R.layout.page_install_version);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        checkRelease = findViewById(R.id.release);
        checkSnapShot = findViewById(R.id.snapshot);
        checkOld = findViewById(R.id.old);
        checkAprilFools = findViewById(R.id.april_fools);
        refresh = findViewById(R.id.refresh);
        failedRefresh = findViewById(R.id.failed_refresh);
        progressBar = findViewById(R.id.progress);
        recyclerView = findViewById(R.id.list);
        search = findViewById(R.id.search);
        statusPanel = findViewById(R.id.status_panel);
        statusProgress = findViewById(R.id.status_progress);
        statusText = findViewById(R.id.status_text);
        statusRetry = findViewById(R.id.status_retry);

        checkRelease.setChecked(true);

        checkRelease.setOnCheckedChangeListener(this);
        checkSnapShot.setOnCheckedChangeListener(this);
        checkOld.setOnCheckedChangeListener(this);
        checkAprilFools.setOnCheckedChangeListener(this);
        refresh.setOnClickListener(this);
        statusRetry.setOnClickListener(this);
        failedRefresh.setOnClickListener(this);

        listener = remoteVersion -> {
            VersionInstallInfoPage page = new VersionInstallInfoPage(getContext(), FCLPage.PAGE_ID_TEMP, remoteVersion.getGameVersion());
            UIManager.getInstance().getDownloadUI().showTempPage(page);
        };

        search.stringProperty().addListener(observable -> renderLoadedContent());

        adapter = new RemoteVersionListAdapter(getContext(), listener);
        recyclerView.setAdapter(adapter);
        recyclerView.setLayoutManager(new LinearLayoutManager(getContext()));

        viewModel = new ViewModelProvider(getActivity()).get(VM_KEY, DownloadListViewModel.class);
        PageFlows.observe(this, viewModel.getState(), this::render);
        viewModel.load("", GameComponentType.GAME, false);
    }

    private void render(DownloadListViewModel.State state) {
        statusRetryResetsFilter = false;
        if (state instanceof DownloadListViewModel.State.Loaded loaded) {
            versions = loaded.getVersions();
            progressBar.setVisibility(View.GONE);
            failedRefresh.setVisibility(View.GONE);
            refresh.setEnabled(true);
            renderLoadedContent();
        } else if (state instanceof DownloadListViewModel.State.Failed failed) {
            progressBar.setVisibility(View.GONE);
            refresh.setEnabled(true);
            if (failed.getLastList().isEmpty()) {
                recyclerView.setVisibility(View.GONE);
                failedRefresh.setVisibility(View.GONE);
                statusPanel.setVisibility(View.VISIBLE);
                statusProgress.setVisibility(View.GONE);
                statusRetry.setVisibility(View.VISIBLE);
                ((com.tungsten.fcllibrary.component.view.FCLButton) statusRetry).setText(R.string.game_list_retry);
                String detail = failed.getError() != null ? failed.getError().getMessage() : null;
                if (detail != null && detail.length() > 120) detail = detail.substring(0, 120);
                statusText.setText(getContext().getString(R.string.game_list_failed)
                        + (detail != null && !detail.isEmpty() ? "\n" + detail : ""));
            } else {
                // 保留已加载的旧列表，仅隐藏覆盖层，瞬时网络故障不掩盖可用数据
                statusPanel.setVisibility(View.GONE);
                recyclerView.setVisibility(View.VISIBLE);
                failedRefresh.setVisibility(View.GONE);
            }
        } else {
            // Idle / Loading：显示明确的加载中转圈与文案，不再留白
            recyclerView.setVisibility(View.GONE);
            failedRefresh.setVisibility(View.GONE);
            progressBar.setVisibility(View.GONE);
            refresh.setEnabled(false);
            statusPanel.setVisibility(View.VISIBLE);
            statusProgress.setVisibility(View.VISIBLE);
            statusText.setText(R.string.game_list_loading);
            statusRetry.setVisibility(View.GONE);
        }
    }

    private void renderLoadedContent() {
        statusRetryResetsFilter = false;
        if (versions.isEmpty()) {
            recyclerView.setVisibility(View.GONE);
            statusPanel.setVisibility(View.VISIBLE);
            statusProgress.setVisibility(View.GONE);
            statusText.setText(R.string.game_list_empty);
            statusRetry.setVisibility(View.VISIBLE);
            ((com.tungsten.fcllibrary.component.view.FCLButton) statusRetry).setText(R.string.game_list_retry);
            return;
        }
        List<ComponentRemoteVersion> filtered = loadVersions();
        if (filtered.isEmpty()) {
            recyclerView.setVisibility(View.GONE);
            statusPanel.setVisibility(View.VISIBLE);
            statusProgress.setVisibility(View.GONE);
            statusText.setText(R.string.game_list_no_match);
            statusRetry.setVisibility(View.VISIBLE);
            ((com.tungsten.fcllibrary.component.view.FCLButton) statusRetry).setText(R.string.game_list_reset_filter);
            statusRetryResetsFilter = true;
        } else {
            statusPanel.setVisibility(View.GONE);
            recyclerView.setVisibility(View.VISIBLE);
        }
        applyFilters();
    }

    private List<ComponentRemoteVersion> loadVersions() {
        return versions.stream()
                .filter(it -> switch (it.getVersionType()) {
                    case RELEASE -> checkRelease.isChecked();
                    case PENDING, UNOBFUSCATED, SNAPSHOT -> {
                        if (checkSnapShot.isChecked()) yield true;
                        else if (checkAprilFools.isChecked())
                            yield GameVersionNumber.asGameVersion(it.getGameVersion()).isAprilFools();
                        yield false;
                    }
                    case OLD -> {
                        if (checkOld.isChecked()) yield true;
                        else if (checkAprilFools.isChecked())
                            yield GameVersionNumber.asGameVersion(it.getGameVersion()).isAprilFools();
                        yield false;
                    }
                    default -> true;
                })
                // getStringValue 在从未 setText 时为 null（原 refreshList 靠先 setText("") 掩盖）
                .filter(it -> it.getGameVersion().contains(Optional.ofNullable(search.getStringValue()).orElse("")))
                .sorted().collect(Collectors.toList());
    }

    private void applyFilters() {
        // 贴顶时顶部新增的条目会落在视野上方，提交完成后再回到顶部；列表已下滑则保留当前位置
        boolean atTop = !recyclerView.canScrollVertically(-1);
        adapter.submitList(new ArrayList<>(loadVersions()), () -> {
            if (atTop) recyclerView.scrollToPosition(0);
        });
    }


    @Override
    public void onClick(View view) {
        if (view == statusRetry && statusRetryResetsFilter) {
            statusRetryResetsFilter = false;
            search.setText("");
            checkRelease.setChecked(true);
            checkSnapShot.setChecked(false);
            checkOld.setChecked(false);
            checkAprilFools.setChecked(false);
            renderLoadedContent();
            return;
        }
        if (view == refresh || view == failedRefresh || view == statusRetry) {
            search.setText("");
            viewModel.load("", GameComponentType.GAME, true);
        }
    }

    @Override
    public void onCheckedChanged(CompoundButton compoundButton, boolean b) {
        if (compoundButton == checkRelease || compoundButton == checkSnapShot || compoundButton == checkOld || compoundButton == checkAprilFools) {
            renderLoadedContent();
        }
    }
}
