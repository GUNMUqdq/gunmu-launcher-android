package com.tungsten.fcl.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import androidx.annotation.NonNull;

import com.tungsten.fcl.R;
import com.tungsten.fcl.util.AuthorConfig;
import com.tungsten.fcl.util.DownloadEta;
import com.tungsten.fcl.util.TaskCancellationAction;
import com.tungsten.fclcore.download.InstallerStepTask;
import com.tungsten.fclcore.fakefx.beans.property.StringProperty;
import com.tungsten.fclcore.fakefx.beans.value.ChangeListener;
import com.tungsten.fclcore.task.DownloadStats;
import com.tungsten.fclcore.task.FileDownloadTask;
import com.tungsten.fclcore.task.Schedulers;
import com.tungsten.fclcore.task.Task;
import com.tungsten.fclcore.task.TaskExecutor;
import com.tungsten.fclcore.task.TaskListener;
import com.tungsten.fcllibrary.component.dialog.FCLDialog;
import com.tungsten.fcllibrary.component.view.FCLButton;
import com.tungsten.fcllibrary.component.view.FCLTextView;

import org.jetbrains.annotations.NotNull;

import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

public class TaskDialog extends FCLDialog implements View.OnClickListener {

    private FCLTextView titleView;
    private FCLTextView speedView;
    private FCLTextView etaView;
    private View cancelButton;
    private ScrollView logScroll;
    private FCLTextView logView;

    private final boolean splashTemplate;
    private TextView percentView;
    private ProgressBar percentBar;
    private VideoView videoView;
    private MediaPlayer splashPlayer;

    private final Handler etaHandler = new Handler(Looper.getMainLooper());
    private Runnable etaRunnable;
    private final Map<Task<?>, Double> activeProgress = new HashMap<>();
    private final Map<Task<?>, ChangeListener<Number>> progressListeners = new HashMap<>();
    private float displayedPercent = 0f;

    private final Map<Task<?>, ChangeListener<String>> messageListeners = new HashMap<>();

    private TaskExecutor executor;
    private TaskListener autoCloseListener;
    private TaskListener messageUpdateListener;
    private TaskListener progressTrackListener;
    private TaskCancellationAction onCancel;
    private final Consumer<FileDownloadTask.SpeedEvent> speedEventHandler;

    /** 当前正在写日志的任务，用于在它结束时清空并隐藏日志区 */
    private Task<?> logTask;

    /** 正在运行安装器处理器的任务（NeoForge/Forge 等），运行期间速度区显示本地安装提示 */
    private final Map<Task<?>, InstallerStepTask> activeStepTasks = new IdentityHashMap<>();
    private String baseTitle = "";

    private TaskListPane taskListPane;
    private ListView taskListView;

    public TaskDialog(@NonNull Context context, @NotNull TaskCancellationAction cancel) {
        this(context, cancel, false);
    }

    /**
     * @param splashTemplate true 时使用与进入启动器一致的加载模板（全屏视频背景 + 品牌栏 + 大百分比 + 底部进度条），
     *                       用于下载游戏/整合包；模组下载仍传 false 使用经典紧凑弹窗。
     */
    @SuppressLint("DefaultLocale")
    public TaskDialog(@NonNull Context context, @NotNull TaskCancellationAction cancel, boolean splashTemplate) {
        super(context);
        this.splashTemplate = splashTemplate;
        setContentView(splashTemplate ? R.layout.dialog_task_splash : R.layout.dialog_task);
        setCancelable(false);

        titleView = findViewById(R.id.title);
        taskListView = findViewById(R.id.list);
        speedView = findViewById(R.id.speed);
        etaView = findViewById(R.id.eta);
        cancelButton = findViewById(R.id.cancel);
        logScroll = findViewById(R.id.logScroll);
        logView = findViewById(R.id.logView);

        if (splashTemplate) {
            percentView = findViewById(R.id.splash_percent);
            percentBar = findViewById(R.id.splash_bar);
            videoView = findViewById(R.id.splash_video);
            TextView brandTitle = findViewById(R.id.splash_brand_title);
            TextView brandSub = findViewById(R.id.splash_brand_subtitle);
            if (brandTitle != null) brandTitle.setText(AuthorConfig.title(context));
            if (brandSub != null) brandSub.setText(AuthorConfig.subtitle(context));
            setupSplashVideo();
        }

        setCancel(cancel);

        cancelButton.setOnClickListener(this);

        // 对话框关闭时解除所有外部持有（executor 的任务监听、任务消息监听、任务列表 View 树），
        // 避免任务完成后整棵 View 树随页面持有的 executor 泄漏
        setOnDismissListener(dialog -> {
            etaHandler.removeCallbacksAndMessages(null);
            releaseSplashPlayer();
            activeStepTasks.clear();
            messageListeners.forEach((task, listener) -> task.messageProperty().removeListener(listener));
            messageListeners.clear();
            Schedulers.androidUIThread().execute(() -> {
                progressListeners.forEach((task, listener) -> task.progressProperty().removeListener(listener));
                progressListeners.clear();
                activeProgress.clear();
            });
            if (executor != null) {
                if (autoCloseListener != null) executor.removeTaskListener(autoCloseListener);
                if (messageUpdateListener != null) executor.removeTaskListener(messageUpdateListener);
                if (progressTrackListener != null) executor.removeTaskListener(progressTrackListener);
            }
            if (taskListPane != null) taskListPane.release();
        });

        speedEventHandler = speedEvent -> {
            String unit = "B/s";
            double speed = speedEvent.getSpeed();
            if (speed > 1024) {
                speed /= 1024;
                unit = "KB/s";
            }
            if (speed > 1024) {
                speed /= 1024;
                unit = "MB/s";
            }
            double finalSpeed = speed;
            String finalUnit = unit;
            Schedulers.androidUIThread().execute(() -> {
                speedView.setText(String.format("%.1f %s", finalSpeed, finalUnit));
            });
        };
        FileDownloadTask.speedEvent.channel(FileDownloadTask.SpeedEvent.class).registerWeak(speedEventHandler);
    }

    @Override
    public void show() {
        super.show();
        if (splashTemplate) {
            Window w = getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(0f);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                lp.height = WindowManager.LayoutParams.MATCH_PARENT;
                w.setAttributes(lp);
                android.view.View content = w.getDecorView().findViewById(android.R.id.content);
                if (content != null && content.getLayoutParams() != null) {
                    content.getLayoutParams().width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                    content.getLayoutParams().height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                    content.setLayoutParams(content.getLayoutParams());
                }
            }
        } else {
            Window w = getWindow();
            if (w != null) {
                android.util.DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
                int width = Math.min((int) (dm.widthPixels * 0.92f), (int) (680 * dm.density));
                w.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }
        // 每 500ms 刷新一次实时速度与预计剩余时间；对话框关闭后自动停止
        if (etaRunnable == null) {
            etaRunnable = new Runnable() {
                @Override
                public void run() {
                    if (!isShowing()) return;
                    updateSpeedAndEta();
                    etaHandler.postDelayed(this, 500L);
                }
            };
        }
        etaHandler.removeCallbacks(etaRunnable);
        etaHandler.post(etaRunnable);
    }

    private void updateSpeedAndEta() {
        if (renderInstallerStatus()) {
            return;
        }
        double bps = DownloadStats.getSpeedBps();
        if (etaView != null) {
            if (splashTemplate || bps > 0) {
                etaView.setText(DownloadEta.globalEtaText(getContext()));
            } else {
                // 非下载阶段不再长时间显示「预计剩余时间估算中…」造成卡死错觉
                etaView.setText("");
            }
        }
        if (!splashTemplate && speedView != null) {
            speedView.setText(bps > 0 ? DownloadEta.formatSpeed(bps) : "0 KB/s");
        }
        if (splashTemplate && speedView != null) {
            String statusTitle = getTitle();
            String file = DownloadStats.getCurrentFileName();
            if (bps > 0) {
                speedView.setText(DownloadEta.formatSpeed(bps));
            }
            if (statusTitle == null || statusTitle.trim().isEmpty()) {
                titleView.setText(file == null || file.isEmpty() ? getContext().getString(R.string.flow_status_downloading) : file);
            }
        }
    }

    private void setupSplashVideo() {
        try {
            videoView.setVideoURI(Uri.parse("android.resource://" + getContext().getPackageName() + "/" + R.raw.gunmu_default_wallpaper));
            videoView.setOnPreparedListener(mp -> {
                splashPlayer = mp;
                mp.setLooping(true);
                mp.setVolume(0f, 0f);
                fitSplashVideo(mp.getVideoWidth(), mp.getVideoHeight());
                try {
                    mp.start();
                } catch (IllegalStateException ignored) {
                }
            });
            videoView.setOnErrorListener((mp, what, extra) -> true);
        } catch (Exception ignored) {
        }
    }

    private void fitSplashVideo(int vw, int vh) {
        if (vw <= 0 || vh <= 0) return;
        android.util.DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
        float scale = Math.max(dm.widthPixels / (float) vw, dm.heightPixels / (float) vh);
        android.view.ViewGroup.LayoutParams lp = videoView.getLayoutParams();
        lp.width = (int) (vw * scale);
        lp.height = (int) (vh * scale);
        videoView.setLayoutParams(lp);
        videoView.setX((dm.widthPixels - lp.width) / 2f);
        videoView.setY((dm.heightPixels - lp.height) / 2f);
    }

    private void releaseSplashPlayer() {
        try {
            if (splashPlayer != null) {
                splashPlayer.release();
                splashPlayer = null;
            }
        } catch (Exception ignored) {
        }
    }

    /** 跟踪任务进度用于全屏模板大百分比显示（平滑平均在途任务进度） */
    private void trackTaskProgress(Task<?> task) {
        Schedulers.androidUIThread().execute(() -> {
            if (!isShowing() || progressListeners.containsKey(task)) return;
            ChangeListener<Number> listener = (obs, oldV, newV) -> {
                activeProgress.put(task, newV.doubleValue());
                refreshSplashPercent();
            };
            progressListeners.put(task, listener);
            task.progressProperty().addListener(listener);
            Double cur = task.progressProperty().get();
            activeProgress.put(task, cur);
            refreshSplashPercent();
        });
    }

    private void untrackTaskProgress(Task<?> task) {
        Schedulers.androidUIThread().execute(() -> {
            ChangeListener<Number> listener = progressListeners.remove(task);
            if (listener != null) task.progressProperty().removeListener(listener);
            activeProgress.remove(task);
            refreshSplashPercent();
        });
    }

    private void refreshSplashPercent() {
        if (!splashTemplate || percentView == null) return;
        double sum = 0;
        int count = 0;
        for (Double v : activeProgress.values()) {
            if (v != null && v >= 0) {
                sum += v;
                count++;
            }
        }
        double target = count > 0 ? (sum / count) * 100.0 : displayedPercent;
        // 单调递增：在途任务池变化（如下载任务完成、本地步骤任务加入）导致均值下降时，进度条绝不倒退
        displayedPercent = (float) Math.max(displayedPercent, Math.max(displayedPercent * 0.5 + target * 0.5, 0.0));
        if (displayedPercent > 99.9) displayedPercent = 99.9f;
        percentView.setText(String.format(Locale.US, "%.1f%%", displayedPercent));
        if (percentBar != null) percentBar.setProgress((int) (displayedPercent * 10f));
    }

    public void setExecutor(TaskExecutor executor) {
        setExecutor(executor, true);
    }

    public void setExecutor(TaskExecutor executor, boolean autoClose) {
        // 换绑执行器前摘掉旧执行器上的监听，避免启动流程多次接入任务时监听在旧执行器上残留
        if (this.executor != null) {
            if (autoCloseListener != null) this.executor.removeTaskListener(autoCloseListener);
            if (messageUpdateListener != null) this.executor.removeTaskListener(messageUpdateListener);
            if (progressTrackListener != null) this.executor.removeTaskListener(progressTrackListener);
            autoCloseListener = null;
            messageUpdateListener = null;
            progressTrackListener = null;
        }
        this.executor = executor;

        if (executor != null) {
            if (autoClose) {
                autoCloseListener = new TaskListener() {
                    @Override
                    public void onStop(boolean success, TaskExecutor executor) {
                        Schedulers.androidUIThread().execute(() -> dismiss());
                    }
                };
                executor.addTaskListener(autoCloseListener);
            }

            // 监听任务消息，实时显示安装器日志
            messageUpdateListener = new TaskListener() {
                @Override
                public void onRunning(Task<?> task) {
                    Schedulers.androidUIThread().execute(() -> {
                        ChangeListener<String> listener = (observable, oldValue, newValue) -> {
                            logTask = task;
                            if (task instanceof InstallerStepTask) {
                                renderInstallerStatus();
                            } else {
                                onInstallerLog(newValue);
                            }
                        };
                        task.messageProperty().addListener(listener);
                        messageListeners.put(task, listener);
                        if (task instanceof InstallerStepTask) {
                            activeStepTasks.put(task, (InstallerStepTask) task);
                            renderInstallerStatus();
                        }
                    });
                }

                @Override
                public void onFinished(Task<?> task) {
                    Schedulers.androidUIThread().execute(() -> {
                        if (activeStepTasks.remove(task) != null) {
                            if (activeStepTasks.isEmpty() && !baseTitle.isEmpty()) {
                                titleView.setString(baseTitle);
                            }
                            updateSpeedAndEta();
                        }
                        removeMessageListener(task);
                        // 写日志的任务结束后清空并隐藏日志区，避免最后一条信息一直占据界面
                        if (logTask == task) {
                            logTask = null;
                            clearLog();
                        }
                    });
                }
            };
            executor.addTaskListener(messageUpdateListener);

            if (splashTemplate) {
                progressTrackListener = new TaskListener() {
                    @Override
                    public void onRunning(Task<?> task) {
                        trackTaskProgress(task);
                    }

                    @Override
                    public void onFinished(Task<?> task) {
                        untrackTaskProgress(task);
                    }
                };
                executor.addTaskListener(progressTrackListener);
            }

            if (taskListPane != null && taskListPane.isDisplayOnly()) {
                // 展示模式（如启动流程的阶段列表）：不重建列表，任务行转发至既有列表
                taskListPane.attachExecutor(executor);
            } else {
                // 多次接入执行器时释放上一个任务列表，避免监听与视图树残留
                if (taskListPane != null) taskListPane.release();
                taskListPane = new TaskListPane(getContext(), executor);
                taskListView.setAdapter(taskListPane);
            }
        }
    }

    /** 纯展示模式：预先固定显示阶段列表，阶段状态由外部流程（如启动协程）驱动 */
    public void setStages(List<String> stages) {
        // 重复调用时释放上一个任务列表，避免监听与视图树残留（与 setExecutor 非展示路径一致）
        if (taskListPane != null) taskListPane.release();
        taskListPane = new TaskListPane(getContext(), stages);
        taskListView.setAdapter(taskListPane);
    }

    /** 标记阶段开始（任意线程可调，展示模式下生效） */
    public void beginStage(String stage) {
        if (taskListPane != null) taskListPane.beginStage(stage);
    }

    /** 标记阶段成功（任意线程可调，展示模式下生效） */
    public void succeedStage(String stage) {
        if (taskListPane != null) taskListPane.succeedStage(stage);
    }

    /** 标记阶段失败（任意线程可调，展示模式下生效） */
    public void failStage(String stage) {
        if (taskListPane != null) taskListPane.failStage(stage);
    }

    /** 更新日志面板内容并滚动到底部 */
    private void onInstallerLog(String message) {
        if (message == null || message.isEmpty())
            return;
        logScroll.setVisibility(View.VISIBLE);
        logView.setText(message);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    /** 清空日志内容并恢复隐藏 */
    private void clearLog() {
        logView.setText("");
        logScroll.setVisibility(View.GONE);
    }

    /** 手动追加一条实时进度文字，供无法接入任务体系的流程使用 */
    public void appendLog(String message) {
        onInstallerLog(message);
    }

    private void removeMessageListener(Task<?> task) {
        ChangeListener<String> listener = messageListeners.remove(task);
        if (listener != null) {
            task.messageProperty().removeListener(listener);
        }
    }

    public StringProperty titleProperty() {
        return titleView.stringProperty();
    }

    public String getTitle() {
        return titleView.getText().toString();
    }

    public void setTitle(String currentState) {
        this.baseTitle = currentState == null ? "" : currentState;
        titleView.setString(currentState);
    }

    /** 有处理器在运行时固定显示步骤摘要与纯日志，返回 true 表示本帧已接管界面刷新 */
    private boolean renderInstallerStatus() {
        if (activeStepTasks.isEmpty()) return false;
        InstallerStepTask current = null;
        for (InstallerStepTask t : activeStepTasks.values()) {
            if (t.getStepHeaderText() != null) current = t;
        }
        if (current == null) return false;
        String header = current.getStepHeaderText();
        titleView.setString(header);
        String logs = current.getInstallerLogText();
        logScroll.setVisibility(View.VISIBLE);
        logView.setText(logs);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        if (speedView != null) {
            speedView.setText(R.string.installer_local_speed_label);
        }
        if (etaView != null) {
            etaView.setText("");
        }
        return true;
    }

    public void setCancel(TaskCancellationAction onCancel) {
        this.onCancel = onCancel;

        cancelButton.setEnabled(onCancel != null);
    }

    @Override
    public void onClick(View view) {
        if (view == cancelButton) {
            Optional.ofNullable(executor).ifPresent(TaskExecutor::cancel);
            onCancel.getCancellationAction().accept(this);
            dismiss();
        }
    }
}
