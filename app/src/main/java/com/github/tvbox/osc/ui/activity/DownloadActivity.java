package com.github.tvbox.osc.ui.activity;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.DownloadTask;
import com.github.tvbox.osc.ui.adapter.DownloadAdapter;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.download.DownloadStore;
import com.github.tvbox.osc.util.download.VideoDownloader;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 下载管理：查看进度、播放、暂停/继续、删除；长按可进入多选批量操作。
 */
public class DownloadActivity extends BaseActivity implements DownloadStore.OnChangedListener {

    private static final int ACTION_PLAY = 0;
    private static final int ACTION_START = 1;
    private static final int ACTION_PAUSE = 2;
    private static final int ACTION_DELETE_FILE = 3;
    private static final int ACTION_REMOVE = 4;

    private DownloadAdapter adapter;
    private TextView tvEmpty;
    private View llSelection;
    private TextView tvSelected;

    /** 多选模式 */
    private boolean selectionMode = false;
    private final Set<String> selectedIds = new LinkedHashSet<>();

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_download;
    }

    @Override
    protected void init() {
        adapter = new DownloadAdapter();
        TvRecyclerView listView = findViewById(R.id.mDownloadList);
        listView.setLayoutManager(new V7LinearLayoutManager(mContext, 1, false));
        listView.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter baseQuickAdapter, View view, int position) {
                DownloadTask task = taskAt(position);
                if (task == null) {
                    return;
                }
                if (selectionMode) {
                    toggleSelection(task);
                } else {
                    showTaskMenu(task);
                }
            }
        });
        adapter.setOnItemLongClickListener(new BaseQuickAdapter.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(BaseQuickAdapter baseQuickAdapter, View view, int position) {
                DownloadTask task = taskAt(position);
                if (task == null) {
                    return false;
                }
                if (!selectionMode) {
                    enterSelection(task);
                } else {
                    toggleSelection(task);
                }
                return true;
            }
        });

        tvEmpty = findViewById(R.id.tvDownloadEmpty);
        llSelection = findViewById(R.id.llDownloadSelection);
        tvSelected = findViewById(R.id.tvDownloadSelected);
        TextView tvDir = findViewById(R.id.tvDownloadDir);
        tvDir.setText("保存目录：" + DownloadStore.getDownloadDir().getAbsolutePath()
                + "（点确定键操作，长按可多选）");

        findViewById(R.id.btnDownloadBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (selectionMode) {
                    exitSelection();
                } else {
                    finish();
                }
            }
        });
        findViewById(R.id.btnDownloadStartAll).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                VideoDownloader.get().startAll();
            }
        });
        findViewById(R.id.btnDownloadPauseAll).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                VideoDownloader.get().pauseAll();
            }
        });
        findViewById(R.id.btnDownloadClearDone).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                DownloadStore.get().clearFinished();
            }
        });

        //多选操作
        findViewById(R.id.btnDownloadSelectAllItems).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                selectAllItems();
            }
        });
        findViewById(R.id.btnDownloadSelectInverseItems).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                inverseSelection();
            }
        });
        findViewById(R.id.btnDownloadBatchStart).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                for (DownloadTask task : selectedTasks()) {
                    if (task.canStart()) {
                        VideoDownloader.get().start(task);
                    }
                }
            }
        });
        findViewById(R.id.btnDownloadBatchPause).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                for (DownloadTask task : selectedTasks()) {
                    if (task.isRunning()) {
                        VideoDownloader.get().pause(task);
                    }
                }
            }
        });
        findViewById(R.id.btnDownloadBatchDelete).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                confirmBatchDelete();
            }
        });
        findViewById(R.id.btnDownloadExitSelect).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                exitSelection();
            }
        });

        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        DownloadStore.get().addListener(this);
        refresh();
    }

    @Override
    protected void onPause() {
        DownloadStore.get().removeListener(this);
        super.onPause();
    }

    @Override
    public void onDownloadTasksChanged() {
        refresh();
    }

    @Override
    public void onBackPressed() {
        if (selectionMode) {
            exitSelection();
            return;
        }
        super.onBackPressed();
    }

    // ==================== 列表刷新 ====================

    private void refresh() {
        List<DownloadTask> tasks = DownloadStore.get().getTasks();
        adapter.setSelectionState(selectionMode, selectedIds);
        if (sameTasks(tasks)) {
            for (int i = 0; i < tasks.size(); i++) {
                adapter.notifyItemChanged(i);
            }
        } else {
            adapter.setNewData(tasks);
        }
        tvEmpty.setVisibility(tasks.isEmpty() ? View.VISIBLE : View.GONE);
        updateSelectionUi();
    }

    /**
     * 任务顺序/数量是否一致：一致时只刷新进度，避免列表跳动、遥控焦点丢失
     */
    private boolean sameTasks(List<DownloadTask> tasks) {
        List<DownloadTask> current = adapter.getData();
        if (current.size() != tasks.size()) {
            return false;
        }
        for (int i = 0; i < tasks.size(); i++) {
            if (!TextUtils.equals(current.get(i).id, tasks.get(i).id)) {
                return false;
            }
        }
        return true;
    }

    private DownloadTask taskAt(int position) {
        if (position < 0 || position >= adapter.getData().size()) {
            return null;
        }
        return adapter.getData().get(position);
    }

    // ==================== 多选 ====================

    private void enterSelection(DownloadTask task) {
        selectionMode = true;
        selectedIds.clear();
        if (task != null) {
            selectedIds.add(task.id);
        }
        refresh();
    }

    private void exitSelection() {
        selectionMode = false;
        selectedIds.clear();
        refresh();
    }

    private void toggleSelection(DownloadTask task) {
        if (task == null) {
            return;
        }
        if (selectedIds.contains(task.id)) {
            selectedIds.remove(task.id);
        } else {
            selectedIds.add(task.id);
        }
        refresh();
    }

    private void selectAllItems() {
        selectedIds.clear();
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            selectedIds.add(task.id);
        }
        refresh();
    }

    private void inverseSelection() {
        Set<String> inverse = new LinkedHashSet<>();
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            if (!selectedIds.contains(task.id)) {
                inverse.add(task.id);
            }
        }
        selectedIds.clear();
        selectedIds.addAll(inverse);
        refresh();
    }

    private List<DownloadTask> selectedTasks() {
        List<DownloadTask> result = new ArrayList<>();
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            if (selectedIds.contains(task.id)) {
                result.add(task);
            }
        }
        return result;
    }

    private void updateSelectionUi() {
        if (llSelection == null) {
            return;
        }
        llSelection.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        if (selectionMode && tvSelected != null) {
            tvSelected.setText("已选 " + selectedIds.size() + " 项");
        }
    }

    private void confirmBatchDelete() {
        final List<DownloadTask> tasks = selectedTasks();
        if (tasks.isEmpty()) {
            Toast.makeText(mContext, "请先勾选要删除的任务", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(mContext)
                .setTitle("删除下载")
                .setMessage("确定删除选中的 " + tasks.size() + " 个任务吗？\n对应的本地文件也会一并删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        for (DownloadTask task : tasks) {
                            VideoDownloader.get().remove(task, true);
                        }
                        exitSelection();
                        Toast.makeText(mContext, "已删除 " + tasks.size() + " 个任务", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    // ==================== 单任务操作 ====================

    private void showTaskMenu(final DownloadTask task) {
        final List<String> actions = new ArrayList<>();
        final List<Integer> codes = new ArrayList<>();
        if (task.isDone()) {
            actions.add("播放");
            codes.add(ACTION_PLAY);
        }
        if (task.isRunning()) {
            actions.add("暂停");
            codes.add(ACTION_PAUSE);
        } else {
            actions.add(task.status == DownloadTask.STATUS_ERROR ? "重新下载" : "开始/继续下载");
            codes.add(ACTION_START);
        }
        actions.add("删除(含文件)");
        codes.add(ACTION_DELETE_FILE);
        actions.add("仅移除任务");
        codes.add(ACTION_REMOVE);

        //完整文件名(含集数)放自定义标题里：系统标题只有一行会把长名字截成"…"，
        //这里允许换行显示(最多 4 行)；
        //注意：本弹窗是"浅底深字"的系统样式，标题色必须跟随主题，
        //不能硬写项目里那个白色 dialog_text_primary(否则白底白字，看起来像没有标题)
        TextView menuTitle = new TextView(mContext);
        menuTitle.setText(task.getDisplayName());
        menuTitle.setTextColor(themeTextColor());
        menuTitle.setMaxLines(4);
        int paddingHorizontal = me.jessyan.autosize.utils.AutoSizeUtils.mm2px(mContext, 30);
        menuTitle.setPadding(paddingHorizontal,
                me.jessyan.autosize.utils.AutoSizeUtils.mm2px(mContext, 20),
                paddingHorizontal, 0);
        com.github.tvbox.osc.util.TextSizeHelper.apply(menuTitle, R.dimen.ts_26);

        new AlertDialog.Builder(mContext)
                .setCustomTitle(menuTitle)
                .setItems(actions.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < 0 || which >= codes.size()) {
                            return;
                        }
                        handleAction(codes.get(which), task);
                    }
                })
                .show();
    }

    /** 取当前主题的正文颜色：系统弹窗是浅底深字，写死白色会看不见 */
    private int themeTextColor() {
        try {
            android.util.TypedValue value = new android.util.TypedValue();
            if (mContext.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true)) {
                if (value.resourceId != 0) {
                    //主题里给的可能是颜色状态列表(如 primary_text_light)，直接取默认色
                    return mContext.getResources().getColorStateList(value.resourceId).getDefaultColor();
                }
                return value.data;
            }
        } catch (Throwable ignored) {
        }
        return android.graphics.Color.BLACK;
    }

    private void handleAction(int action, DownloadTask task) {
        switch (action) {
            case ACTION_PLAY:
                playTask(task);
                break;
            case ACTION_START:
                VideoDownloader.get().start(task);
                break;
            case ACTION_PAUSE:
                VideoDownloader.get().pause(task);
                break;
            case ACTION_DELETE_FILE:
                VideoDownloader.get().remove(task, true);
                Toast.makeText(mContext, "已删除任务与文件", Toast.LENGTH_SHORT).show();
                break;
            case ACTION_REMOVE:
                VideoDownloader.get().remove(task, false);
                Toast.makeText(mContext, "已移除任务(文件保留)", Toast.LENGTH_SHORT).show();
                break;
            default:
                break;
        }
    }

    /**
     * 用系统播放器打开已下载的视频
     */
    private void playTask(DownloadTask task) {
        File file = TextUtils.isEmpty(task.filePath) ? null : new File(task.filePath);
        if (file == null || !file.exists() || file.length() <= 0) {
            //任务还在却找不到文件：多是被同名任务覆盖/删掉，或当初压根没落盘
            Toast.makeText(mContext,
                    (file == null ? "该任务没有本地文件" : "本地文件已丢失：" + task.filePath)
                            + "，请重新下载",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(mContext, getPackageName() + ".fileprovider", file);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "video/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Throwable th) {
            th.printStackTrace();
            Toast.makeText(mContext, "没有找到可用的播放器", Toast.LENGTH_SHORT).show();
        }
    }
}
