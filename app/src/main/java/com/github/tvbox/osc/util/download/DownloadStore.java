package com.github.tvbox.osc.util.download;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.DownloadTask;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 下载任务存储：内存列表 + JSON 落盘(filesDir/download_tasks.json)。
 */
public class DownloadStore {

    private static final String TASK_FILE = "download_tasks.json";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static DownloadStore instance;

    public interface OnChangedListener {
        void onDownloadTasksChanged();
    }

    private final List<DownloadTask> tasks = new ArrayList<>();
    private final CopyOnWriteArrayList<OnChangedListener> listeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Gson gson = new Gson();

    private DownloadStore() {
        load();
    }

    public static synchronized DownloadStore get() {
        if (instance == null) {
            instance = new DownloadStore();
        }
        return instance;
    }

    /** 已解析到的下载目录(避免每次调用都探测写权限) */
    private static File resolvedDir;

    /**
     * 下载目录：优先公共 Download/TVBox（常见的 Download 文件夹，文件管理器/网盘客户端都能看到），
     * 分区存储等情况下公共目录不可写时，回退到应用外部私有目录，最后回退内部目录。
     */
    public static File getDownloadDir() {
        if (resolvedDir != null && resolvedDir.exists()) {
            return resolvedDir;
        }
        File publicDir = publicDownloadDir();
        if (publicDir != null && ensureWritable(publicDir)) {
            resolvedDir = publicDir;
            com.github.tvbox.osc.util.LOG.i("echo-download-dir: " + publicDir.getAbsolutePath());
            return publicDir;
        }
        File fallback = null;
        try {
            fallback = App.getInstance().getExternalFilesDir("download");
        } catch (Throwable th) {
            th.printStackTrace();
        }
        if (fallback == null) {
            fallback = new File(App.getInstance().getFilesDir(), "download");
        }
        if (!fallback.exists()) {
            fallback.mkdirs();
        }
        resolvedDir = fallback;
        com.github.tvbox.osc.util.ErrorLogger.record(com.github.tvbox.osc.util.ErrorLogger.TYPE_DOWNLOAD,
                "公共 Download 目录不可写(Android 11+ 需\"所有文件访问\"权限或存储权限未授权)，"
                        + "已改用: " + fallback.getAbsolutePath());
        return fallback;
    }

    /**
     * 权限变化后重新探测下载目录(例如用户刚授权了存储权限)
     */
    public static void resetDownloadDir() {
        resolvedDir = null;
    }

    /** 公共 Download/TVBox 目录 */
    private static File publicDownloadDir() {
        try {
            File downloads = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            if (downloads == null) {
                return null;
            }
            return new File(downloads, "TVBox");
        } catch (Throwable th) {
            return null;
        }
    }

    /**
     * 目录是否真的可写：分区存储下 mkdirs 可能"成功"但写入仍然失败，所以要实际写一个探测文件。
     */
    private static boolean ensureWritable(File dir) {
        try {
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                return false;
            }
            File probe = new File(dir, ".tvbox_write_test");
            FileOutputStream out = new FileOutputStream(probe);
            try {
                out.write(1);
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            probe.delete();
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    private File taskFile() {
        return new File(App.getInstance().getFilesDir(), TASK_FILE);
    }

    public synchronized List<DownloadTask> getTasks() {
        return new ArrayList<>(tasks);
    }

    public synchronized boolean isEmpty() {
        return tasks.isEmpty();
    }

    public synchronized DownloadTask find(String id) {
        for (DownloadTask task : tasks) {
            if (task.id.equals(id)) {
                return task;
            }
        }
        return null;
    }

    public synchronized void add(DownloadTask task) {
        if (task == null) {
            return;
        }
        tasks.add(0, task);
        persist();
        notifyChanged();
    }

    /**
     * 状态变化时调用：落盘并通知界面
     */
    public synchronized void update(DownloadTask task) {
        if (task != null && find(task.id) == null) {
            tasks.add(0, task);
        }
        persist();
        notifyChanged();
    }

    /**
     * 仅通知界面刷新(进度变化，不落盘)
     */
    public void notifyChanged() {
        if (listeners.isEmpty()) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (OnChangedListener listener : listeners) {
                    try {
                        listener.onDownloadTasksChanged();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public void remove(DownloadTask task, boolean deleteFile) {
        if (task == null) {
            return;
        }
        synchronized (this) {
            tasks.remove(task);
        }
        if (deleteFile && !TextUtils.isEmpty(task.filePath)) {
            deleteQuietly(task.filePath);
        }
        persist();
        notifyChanged();
    }

    /**
     * 清空已完成的任务(含文件)
     */
    public void clearFinished() {
        List<DownloadTask> finished = new ArrayList<>();
        synchronized (this) {
            for (DownloadTask task : tasks) {
                if (task.isDone()) {
                    finished.add(task);
                }
            }
            tasks.removeAll(finished);
        }
        for (DownloadTask task : finished) {
            if (!TextUtils.isEmpty(task.filePath)) {
                deleteQuietly(task.filePath);
            }
        }
        persist();
        notifyChanged();
    }

    public void addListener(OnChangedListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(OnChangedListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public synchronized void persist() {
        File target = taskFile();
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try {
            //先写临时文件再改名：直接往正式文件上覆盖写的话，一旦进程在写的过程中被杀
            //(最典型的就是安装新版本 apk，系统会强杀本进程)，正式文件就会变成空的或半截，
            //下次启动解析不出来，下载任务与进度就全丢了
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(gson.toJson(tasks).getBytes(UTF8));
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            if (tmp.renameTo(target)) {
                return;
            }
            if (target.exists() && target.delete() && tmp.renameTo(target)) {
                return;
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        //改名失败(个别存储不支持)：退回直接覆盖写，至少把这次进度存下去
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target);
            out.write(gson.toJson(tasks).getBytes(UTF8));
            out.flush();
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            tmp.delete();
        }
    }

    private void load() {
        File target = taskFile();
        List<DownloadTask> list = readTasks(target);
        boolean restored = false;
        if (list == null) {
            //正式文件读不出来(空文件/半截 JSON，多半是上次写的时候进程被杀)：
            //试试"写到一半留下的临时文件"，它反而是完整的那份
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            list = readTasks(tmp);
            restored = list != null;
        }
        if (list != null) {
            tasks.addAll(list);
        }
        //进程被杀时留下的"下载中"任务，重启后一律置为暂停，等用户主动继续
        for (DownloadTask task : tasks) {
            if (task.status == DownloadTask.STATUS_RUNNING) {
                task.status = DownloadTask.STATUS_PAUSED;
                task.message = "上次下载被中断";
            }
        }
        if (restored) {
            //用恢复出来的内容把正式文件补回去
            persist();
        }
    }

    /** 读任务文件；不存在、为空或解析失败都返回 null */
    private List<DownloadTask> readTasks(File file) {
        FileInputStream in = null;
        try {
            if (file == null || !file.exists() || file.length() <= 0) {
                return null;
            }
            in = new FileInputStream(file);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] data = new byte[8192];
            int len;
            while ((len = in.read(data)) > 0) {
                buffer.write(data, 0, len);
            }
            List<DownloadTask> list = gson.fromJson(new String(buffer.toByteArray(), UTF8),
                    new TypeToken<List<DownloadTask>>() {
                    }.getType());
            return list != null && !list.isEmpty() ? list : null;
        } catch (Throwable th) {
            th.printStackTrace();
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void deleteQuietly(String path) {
        try {
            File file = new File(path);
            if (file.exists()) {
                file.delete();
            }
        } catch (Throwable ignored) {
        }
    }
}
