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
import com.github.tvbox.osc.bean.DramaGroupItem;
import com.github.tvbox.osc.ui.adapter.DramaAdapter;
import com.github.tvbox.osc.ui.dialog.EpisodePickDialog;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.cache.VodCacheManager;
import com.github.tvbox.osc.util.download.DownloadStore;
import com.github.tvbox.osc.util.download.VideoDownloader;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 下载管理：分「点播缓存」「下载缓存」两个界面；每个界面按剧集分组(一部剧一行)，
 * 点某部剧列出"已缓存/已下载"的集，点某一集直接播放(尽量回到详情页并自动播放、带弹幕)。
 */
public class DownloadActivity extends BaseActivity implements DownloadStore.OnChangedListener {

    private static final int[] KEEP_OPTIONS = {5, 10, 15, 20, 30};

    private DramaAdapter adapter;
    private TextView tvEmpty;
    private TextView btnTabCache;
    private TextView btnTabDownload;
    private TextView btnCacheKeep;
    private View btnStartAll;
    private View btnPauseAll;
    private View btnClearDone;

    /** true=点播缓存界面；false=下载缓存界面 */
    private boolean cacheTab = true;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_download;
    }

    @Override
    protected void init() {
        adapter = new DramaAdapter();
        TvRecyclerView listView = findViewById(R.id.mDownloadList);
        listView.setLayoutManager(new V7LinearLayoutManager(mContext, 1, false));
        listView.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter baseQuickAdapter, View view, int position) {
                if (position < 0 || position >= adapter.getData().size()) {
                    return;
                }
                showEpisodePicker(adapter.getData().get(position));
            }
        });
        adapter.setOnItemLongClickListener(new BaseQuickAdapter.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(BaseQuickAdapter baseQuickAdapter, View view, int position) {
                if (position < 0 || position >= adapter.getData().size()) {
                    return false;
                }
                showCardMenu(adapter.getData().get(position));
                return true;
            }
        });

        tvEmpty = findViewById(R.id.tvDownloadEmpty);
        btnTabCache = findViewById(R.id.btnTabCache);
        btnTabDownload = findViewById(R.id.btnTabDownload);
        btnCacheKeep = findViewById(R.id.btnCacheKeep);
        btnStartAll = findViewById(R.id.btnDownloadStartAll);
        btnPauseAll = findViewById(R.id.btnDownloadPauseAll);
        btnClearDone = findViewById(R.id.btnDownloadClearDone);
        TextView tvDir = findViewById(R.id.tvDownloadDir);

        findViewById(R.id.btnDownloadBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                finish();
            }
        });
        btnTabCache.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                switchTab(true);
            }
        });
        btnTabDownload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                switchTab(false);
            }
        });
        btnCacheKeep.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                cycleKeepCount();
            }
        });
        btnStartAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                VideoDownloader.get().startAll();
            }
        });
        btnPauseAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                VideoDownloader.get().pauseAll();
            }
        });
        btnClearDone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                confirmDeleteAll();
            }
        });

        tvDir.setText("点播缓存：播放时自动生成，点剧集查看已缓存的集；下载缓存：保存目录 "
                + DownloadStore.getDownloadDir().getAbsolutePath());
        updateTabUi();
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

    private void switchTab(boolean cache) {
        if (cacheTab == cache) {
            return;
        }
        cacheTab = cache;
        updateTabUi();
        refresh();
    }

    private void updateTabUi() {
        int active = mContext.getResources().getColor(R.color.color_02F8E1);
        int normal = android.graphics.Color.WHITE;
        btnTabCache.setTextColor(cacheTab ? active : normal);
        btnTabDownload.setTextColor(cacheTab ? normal : active);
        btnCacheKeep.setVisibility(cacheTab ? View.VISIBLE : View.GONE);
        btnStartAll.setVisibility(cacheTab ? View.GONE : View.VISIBLE);
        btnPauseAll.setVisibility(cacheTab ? View.GONE : View.VISIBLE);
        //全部删除 两个界面都显示：下载缓存=删全部下载，点播缓存=清全部缓存
        btnClearDone.setVisibility(View.VISIBLE);
        if (cacheTab) {
            btnCacheKeep.setText("保留 " + VodCacheManager.get().getKeepCount() + " 集");
        }
    }

    private void cycleKeepCount() {
        int current = VodCacheManager.get().getKeepCount();
        int next = KEEP_OPTIONS[0];
        for (int option : KEEP_OPTIONS) {
            if (option > current) {
                next = option;
                break;
            }
        }
        VodCacheManager.get().setKeepCount(next);
        VodCacheManager.get().prune();
        btnCacheKeep.setText("保留 " + next + " 集");
        Toast.makeText(mContext, "点播缓存保留 " + next + " 集(超出自动删最旧)", Toast.LENGTH_SHORT).show();
        refresh();
    }

    /** 全部删除：下载界面删全部下载任务(含文件)；点播缓存界面清空全部缓存。均先确认。 */
    private void confirmDeleteAll() {
        final boolean cache = cacheTab;
        String msg = cache ? "确定清空全部点播缓存吗？（不影响手动下载）" : "确定删除全部下载任务及其文件吗？";
        new AlertDialog.Builder(mContext)
                .setTitle("全部删除")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (cache) {
                            VodCacheManager.get().clear();
                        } else {
                            java.util.List<DownloadTask> tasks = new java.util.ArrayList<>(DownloadStore.get().getTasks());
                            for (DownloadTask t : tasks) {
                                VideoDownloader.get().remove(t, true);
                            }
                        }
                        Toast.makeText(mContext, cache ? "已清空点播缓存" : "已删除全部下载", Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                })
                .show();
    }

    private void refresh() {
        List<DramaGroupItem> groups = cacheTab ? buildCacheGroups() : buildDownloadGroups();
        adapter.setNewData(groups);
        tvEmpty.setText(cacheTab ? "暂无点播缓存" : "暂无下载");
        tvEmpty.setVisibility(groups.isEmpty() ? View.VISIBLE : View.GONE);
        updateTabUi();
    }

    private List<DramaGroupItem> buildCacheGroups() {
        List<DramaGroupItem> result = new ArrayList<>();
        for (VodCacheManager.Group group : VodCacheManager.get().getGroups()) {
            DramaGroupItem item = new DramaGroupItem();
            item.title = group.title;
            item.cover = group.cover;
            item.downloadTab = false;
            for (VodCacheManager.Entry e : group.episodes) {
                DramaGroupItem.EpisodeItem ep = new DramaGroupItem.EpisodeItem();
                ep.name = e.episode;
                ep.title = e.title;
                ep.cover = e.cover;
                ep.sourceKey = e.sourceKey;
                ep.playFlag = e.playFlag;
                ep.vodId = e.vodId;
                ep.downloadTab = false;
                ep.entry = e;
                ep.progress = 100;
                item.episodes.add(ep);
            }
            item.episodeCount = item.episodes.size();
            result.add(item);
        }
        return result;
    }

    private List<DramaGroupItem> buildDownloadGroups() {
        Map<String, DramaGroupItem> map = new LinkedHashMap<>();
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            if (task == null) {
                continue;
            }
            String title = TextUtils.isEmpty(task.title) ? "未命名" : task.title;
            DramaGroupItem group = map.get(title);
            if (group == null) {
                group = new DramaGroupItem();
                group.title = title;
                group.cover = task.cover;
                group.sourceKey = task.sourceKey;
                group.vodId = task.vodId;
                group.downloadTab = true;
                map.put(title, group);
            }
            if (TextUtils.isEmpty(group.cover) && !TextUtils.isEmpty(task.cover)) {
                group.cover = task.cover;
            }
            DramaGroupItem.EpisodeItem ep = new DramaGroupItem.EpisodeItem();
            ep.name = task.episode;
            ep.title = title;
            ep.cover = task.cover;
            ep.sourceKey = task.sourceKey;
            ep.playFlag = task.playFlag;
            ep.vodId = task.vodId;
            ep.downloadTab = true;
            ep.task = task;
            ep.status = task.status;
            ep.progress = task.getProgress();
            ep.sizeText = task.getSizeText();
            group.episodes.add(ep);
            if (task.isRunning()) {
                group.downloading = true;
                group.progress = Math.max(group.progress, task.getProgress());
            }
        }
        for (DramaGroupItem group : map.values()) {
            group.episodeCount = group.episodes.size();
        }
        return new ArrayList<>(map.values());
    }

    /** 长按剧集卡片：对"这一部剧的全部集"批量操作(暂停/开始/删除) */
    private void showCardMenu(final DramaGroupItem group) {
        if (group == null) {
            return;
        }
        final java.util.List<String> actions = new java.util.ArrayList<>();
        final java.util.List<Integer> codes = new java.util.ArrayList<>();
        if (group.downloadTab) {
            boolean anyRunning = false;
            boolean anyStartable = false;
            for (DramaGroupItem.EpisodeItem ep : group.episodes) {
                if (ep.task == null) continue;
                if (ep.task.isRunning()) anyRunning = true;
                if (ep.task.canStart()) anyStartable = true;
            }
            if (anyRunning) {
                actions.add("暂停本剧下载");
                codes.add(1);
            }
            if (anyStartable) {
                actions.add("开始/继续下载本剧");
                codes.add(2);
            }
            actions.add("删除本剧下载（含文件）");
            codes.add(3);
        } else {
            actions.add("删除本剧全部点播缓存");
            codes.add(3);
        }
        actions.add("取消");
        codes.add(0);
        new AlertDialog.Builder(mContext)
                .setTitle(group.title)
                .setItems(actions.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < 0 || which >= codes.size()) {
                            return;
                        }
                        int code = codes.get(which);
                        if (code == 1) {
                            for (DramaGroupItem.EpisodeItem ep : group.episodes) {
                                if (ep.task != null && ep.task.isRunning()) {
                                    VideoDownloader.get().pause(ep.task);
                                }
                            }
                            Toast.makeText(mContext, "已暂停本剧下载", Toast.LENGTH_SHORT).show();
                        } else if (code == 2) {
                            for (DramaGroupItem.EpisodeItem ep : group.episodes) {
                                if (ep.task != null && ep.task.canStart()) {
                                    VideoDownloader.get().start(ep.task);
                                }
                            }
                            Toast.makeText(mContext, "已开始本剧下载", Toast.LENGTH_SHORT).show();
                        } else if (code == 3) {
                            for (DramaGroupItem.EpisodeItem ep : group.episodes) {
                                if (group.downloadTab) {
                                    if (ep.task != null) {
                                        VideoDownloader.get().remove(ep.task, true);
                                    }
                                } else {
                                    if (ep.entry != null) {
                                        VodCacheManager.get().removeEntry(ep.entry);
                                    }
                                }
                            }
                            Toast.makeText(mContext,
                                    group.downloadTab ? "已删除本剧下载" : "已删除本剧全部点播缓存",
                                    Toast.LENGTH_SHORT).show();
                            refresh();
                        }
                    }
                })
                .show();
    }

    /** 弹层：只列这部剧"已缓存/已下载"的集，点某一集直接播放 */
    private void showEpisodePicker(final DramaGroupItem group) {
        if (group == null || group.episodes.isEmpty()) {
            return;
        }
        new EpisodePickDialog(mContext, group.title, group.episodes, new EpisodePickDialog.OnPick() {
            @Override
            public void onPick(DramaGroupItem.EpisodeItem ep) {
                playEpisode(ep);
            }
        }).show();
    }

    private void playEpisode(DramaGroupItem.EpisodeItem ep) {
        if (ep == null) {
            return;
        }
        //优先回到详情页自动播放这一集：会走原有播放逻辑(本地缓存优先 + 自动加载弹幕)
        if (!TextUtils.isEmpty(ep.vodId) && !TextUtils.isEmpty(ep.sourceKey)) {
            Intent intent = new Intent(mContext, DetailActivity.class);
            intent.putExtra("id", ep.vodId);
            intent.putExtra("sourceKey", ep.sourceKey);
            intent.putExtra("title", ep.title);
            intent.putExtra("picture", ep.cover);
            intent.putExtra("autoPlayEpisode", ep.name);
            intent.putExtra("autoPlayPlayFlag", ep.playFlag == null ? "" : ep.playFlag);
            startActivity(intent);
            return;
        }
        //缺少详情信息：下载缓存有本地文件就直接用系统播放器播本地(无弹幕)
        if (ep.task != null && !TextUtils.isEmpty(ep.task.filePath)) {
            File file = new File(ep.task.filePath);
            if (file.exists() && file.length() > 0) {
                playLocalFile(file);
                return;
            }
        }
        Toast.makeText(mContext, "缺少剧集信息，无法直接播放", Toast.LENGTH_SHORT).show();
    }

    private void playLocalFile(File file) {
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
