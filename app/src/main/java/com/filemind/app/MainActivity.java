package com.filemind.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.filemind.nearby.android.BluetoothDiscoveryController;
import com.filemind.nearby.android.BluetoothPermissionPolicy;
import com.filemind.nearby.android.BluetoothVisibility;
import com.filemind.nearby.android.IncomingTransferServer;
import com.filemind.nearby.android.OutgoingTransferClient;
import com.filemind.nearby.android.ReceiverConsentGate;
import com.filemind.nearby.android.SafDirectoryWriter;
import com.filemind.nearby.android.SafFolderScanner;
import com.filemind.nearby.android.TransferHistoryDb;
import com.filemind.nearby.android.TransferPickerIntents;
import com.filemind.nearby.android.UriTransferSource;
import com.filemind.nearby.core.CancellationToken;
import com.filemind.nearby.core.FolderDirectoryManifest;
import com.filemind.nearby.core.FolderTransferTaskState;
import com.filemind.nearby.core.TransferBatch;
import com.filemind.nearby.core.TransferRequest;

import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground-only FileMind P1 shell. No background scanning or silent transfer. */
public final class MainActivity extends Activity {
    private static final int REQ_FILE = 10;
    private static final int REQ_DIRECTORY = 11;
    private static final int REQ_DISCOVERABLE = 12;
    private static final int REQ_ENABLE_BT = 13;
    private static final int REQ_SEND_PERMISSIONS = 14;
    private static final int REQ_RECEIVE_PERMISSIONS = 15;
    private static final int REQ_FOLDER = 16;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, BluetoothDevice> foundDevices = new LinkedHashMap<>();
    private BluetoothAdapter adapter;
    private BluetoothDiscoveryController discovery;
    private IncomingTransferServer receiverServer;
    private volatile OutgoingTransferClient senderClient;
    private volatile CancellationToken senderToken;
    private final List<UriTransferSource> selectedSources = new ArrayList<>();
    private FolderDirectoryManifest selectedFolderManifest = FolderDirectoryManifest.empty();
    private List<String> selectedFolderManifestLines = new ArrayList<>();
    private Button viewFolderManifestButton;
    private Button resumeFolderTaskButton;
    private Uri receiveTree;
    private Uri selectedSourceTree;
    private String activeFolderTaskId;
    private String pendingResumeTaskId;
    private int selectedFolderDirectoryCount;
    private TransferRequest incomingRequest;
    private String incomingPeer = "Nearby device";
    private volatile boolean sending;
    private volatile boolean explicitSendCancel;
    private volatile boolean backgroundPause;
    private volatile boolean batchCancelRequested;
    private boolean receiverStarting;

    private LinearLayout content;
    private TextView statusText;
    private TextView selectedFileText;
    private TextView devicesHeading;
    private TextView progressText;
    private TextView historyText;
    private LinearLayout deviceList;
    private ProgressBar progressBar;
    private Button cancelButton;
    private Button stopReceiveButton;
    private TransferHistoryDb history;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        adapter = BluetoothAdapter.getDefaultAdapter();
        history = new TransferHistoryDb(this);
        history.recoverRunningFolderTasks();
        SharedPreferences prefs = getSharedPreferences("filemind", MODE_PRIVATE);
        String tree = prefs.getString("receive_tree", null);
        if (tree != null) receiveTree = Uri.parse(tree);
        buildUi();
        updateBluetoothStatus();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(22), dp(20), dp(28));
        content.setBackgroundColor(0xFFF6F7FB);
        scroll.addView(content);
        setContentView(scroll);

        TextView brand = text("FileMind", 30, 0xFF17233D, true);
        content.addView(brand);
        TextView subtitle = text("本地文件管家 · Nearby Transfer", 14, 0xFF667085, false);
        content.addView(subtitle, margin(0, 3, 0, 18));

        LinearLayout statusCard = card();
        statusText = text("正在检查蓝牙状态…", 14, 0xFF334155, false);
        statusCard.addView(statusText);
        content.addView(statusCard, margin(0, 0, 0, 16));

        section("发送文件");
        selectedFileText = text("尚未选择文件。", 14, 0xFF667085, false);
        content.addView(selectedFileText, margin(0, 2, 0, 8));
        addButton("① 选择文件（支持多选，最多 100 个）", 0xFF315CDA, v -> chooseFile());
        addButton("选择文件夹（递归扫描，最多 100 个文件）", 0xFF315CDA, v -> chooseSourceFolder());
        resumeFolderTaskButton = addButton("恢复未完成文件夹任务", 0xFF18794E, v -> chooseFolderTaskToResume());
        viewFolderManifestButton = addButton("查看完整文件夹清单", 0xFF475467, v -> showFolderManifest());
        viewFolderManifestButton.setVisibility(View.GONE);
        refreshResumeFolderTaskButton();
        addButton("② 搜索附近设备", 0xFF315CDA, v -> startDiscovery());
        devicesHeading = text("附近设备", 13, 0xFF667085, true);
        content.addView(devicesHeading, margin(0, 12, 0, 6));
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        content.addView(deviceList);

        section("接收文件");
        TextView folderText = text("接收文件只会保存到你主动选择的目录。", 13, 0xFF667085, false);
        content.addView(folderText, margin(0, 2, 0, 8));
        addButton("选择接收目录", 0xFF18794E, v -> chooseReceiveDirectory());
        addButton("开启限时接收（默认 120 秒）", 0xFF18794E, v -> startReceive());
        stopReceiveButton = addButton("结束接收模式", 0xFF64748B, v -> stopReceiveMode());
        stopReceiveButton.setEnabled(false);

        section("传输状态");
        progressText = text("等待传输。", 13, 0xFF667085, false);
        content.addView(progressText, margin(0, 2, 0, 6));
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgress(0);
        content.addView(progressBar, new LinearLayout.LayoutParams(-1, dp(8)));
        cancelButton = addButton("取消当前传输", 0xFFB42318, v -> cancelCurrentTransfer());
        cancelButton.setEnabled(false);

        section("传输记录");
        addButton("刷新传输记录", 0xFF475467, v -> showHistory());
        historyText = text("暂无记录。", 13, 0xFF667085, false);
        content.addView(historyText, margin(0, 6, 0, 0));

        TextView privacy = text("隐私保护：默认不可见；接收方每次必须明确同意；离开前台即停止传输，不进行静默后台扫描或接收。", 12, 0xFF667085, false);
        content.addView(privacy, margin(0, 22, 0, 0));
    }

    private void section(String title) {
        TextView t = text(title, 18, 0xFF17233D, true);
        content.addView(t, margin(0, 18, 0, 6));
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(13), dp(14), dp(13));
        box.setBackgroundColor(0xFFFFFFFF);
        return box;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private Button addButton(String label, int color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextColor(0xFFFFFFFF);
        b.setTextSize(14); b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        b.setOnClickListener(click);
        content.addView(b, margin(0, 5, 0, 3));
        return b;
    }

    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom)); return p;
    }

    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    private void updateBluetoothStatus() {
        if (adapter == null) statusText.setText("此设备没有可用的 Bluetooth Classic 硬件。可使用后续 P2 局域网传输。");
        else {
            try { statusText.setText(adapter.isEnabled() ? "蓝牙已开启 · 默认不可见" : "蓝牙已关闭 · 需要时由你确认开启"); }
            catch (SecurityException e) { statusText.setText("需要附近设备权限才能读取蓝牙状态。"); }
        }
    }

    private boolean ensurePermissions(String[] permissions, int requestCode) {
        if (Build.VERSION.SDK_INT < 23 || BluetoothPermissionPolicy.hasAll(this, permissions)) return true;
        requestPermissions(BluetoothPermissionPolicy.missing(this, permissions), requestCode);
        statusText.setText("请在系统权限窗口中授权；拒绝后不会扫描、连接或开启可见性。");
        return false;
    }

    private boolean ensureBluetoothEnabled() {
        if (adapter == null) { toast("设备不支持蓝牙"); return false; }
        try {
            if (adapter.isEnabled()) return true;
            startActivityForResult(BluetoothVisibility.enableBluetoothIntent(), REQ_ENABLE_BT);
            return false;
        } catch (SecurityException e) { toast("缺少蓝牙连接权限"); return false; }
    }

    private void chooseFile() {
        if (!ensurePermissions(BluetoothPermissionPolicy.senderPermissions(), REQ_SEND_PERMISSIONS)) return;
        Intent intent = TransferPickerIntents.openMultipleFiles();
        startActivityForResult(intent, REQ_FILE);
    }

    private void chooseSourceFolder() {
        startActivityForResult(TransferPickerIntents.chooseSourceDirectory(), REQ_FOLDER);
    }

    private void showFolderManifest() {
        if (selectedFolderManifestLines.isEmpty()) { toast("当前没有文件夹清单"); return; }
        StringBuilder listing = new StringBuilder();
        for (String line : selectedFolderManifestLines) listing.append(line).append("\n");
        ScrollView scroll = new ScrollView(this);
        TextView body = text(listing.toString(), 13, 0xFF334155, false);
        body.setPadding(dp(16), dp(10), dp(16), dp(10));
        scroll.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("完整文件夹清单 · " + selectedFolderManifestLines.size() + " 项")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void refreshResumeFolderTaskButton() {
        if (resumeFolderTaskButton == null || history == null) return;
        try {
            int count = history.resumableFolderTasks().size();
            resumeFolderTaskButton.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
            resumeFolderTaskButton.setText(count == 1 ? "恢复未完成文件夹任务"
                    : "恢复未完成文件夹任务（" + count + "）");
        } catch (Exception e) {
            resumeFolderTaskButton.setVisibility(View.GONE);
        }
    }

    private void chooseFolderTaskToResume() {
        List<TransferHistoryDb.FolderTaskSummary> tasks = history.resumableFolderTasks();
        if (tasks.isEmpty()) {
            refreshResumeFolderTaskButton();
            toast("没有可恢复的文件夹任务");
            return;
        }
        String[] labels = new String[tasks.size()];
        for (int i = 0; i < tasks.size(); i++) {
            TransferHistoryDb.FolderTaskSummary task = tasks.get(i);
            labels[i] = task.peerLabel + " · " + task.status + " · "
                    + task.totalFiles + " 个文件 · " + formatBytes(task.totalBytes);
        }
        new AlertDialog.Builder(this)
                .setTitle("选择要恢复的文件夹任务")
                .setItems(labels, (dialog, which) -> requestFolderTaskResume(tasks.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestFolderTaskResume(TransferHistoryDb.FolderTaskSummary task) {
        Uri tree;
        try { tree = Uri.parse(task.sourceTreeUri); }
        catch (RuntimeException e) { toast("保存的文件夹授权信息无效，请重新选择原文件夹"); return; }
        if (!hasPersistedReadPermission(tree)) {
            pendingResumeTaskId = task.taskId;
            new AlertDialog.Builder(this)
                    .setTitle("需要重新授权源文件夹")
                    .setMessage("Android 当前没有该文件夹的持久读取授权。请重新选择之前使用的同一个文件夹；不会自动访问其他目录。")
                    .setNegativeButton("取消", (d, w) -> pendingResumeTaskId = null)
                    .setPositiveButton("重新选择文件夹", (d, w) -> chooseSourceFolder())
                    .show();
            return;
        }
        prepareFolderTaskResume(task.taskId, tree);
    }

    private boolean hasPersistedReadPermission(Uri tree) {
        try {
            for (android.content.UriPermission permission : getContentResolver().getPersistedUriPermissions()) {
                if (permission.isReadPermission() && tree.equals(permission.getUri())) return true;
            }
        } catch (SecurityException ignored) {}
        return false;
    }

    private boolean sameFolderTree(Uri saved, Uri selected) {
        try {
            return saved != null && selected != null
                    && saved.getAuthority() != null
                    && saved.getAuthority().equals(selected.getAuthority())
                    && DocumentsContract.isTreeUri(saved) && DocumentsContract.isTreeUri(selected)
                    && DocumentsContract.getTreeDocumentId(saved).equals(
                            DocumentsContract.getTreeDocumentId(selected));
        } catch (RuntimeException e) { return false; }
    }

    private void prepareFolderTaskResume(String taskId, Uri tree) {
        progressText.setText("正在核对文件夹任务与源文件清单…");
        io.execute(() -> {
            try {
                TransferHistoryDb.FolderTaskSummary task = history.getFolderTask(taskId);
                if (task == null || !FolderTransferTaskState.canResumeTask(task.status)) {
                    throw new java.io.IOException("FOLDER_TASK_NOT_RESUMABLE");
                }
                Uri savedTree = Uri.parse(task.sourceTreeUri);
                if (!sameFolderTree(savedTree, tree)) {
                    throw new java.io.IOException("SELECTED_FOLDER_DOES_NOT_MATCH_SAVED_TASK");
                }
                SafFolderScanner.ScanResult scan = SafFolderScanner.scan(this, tree);
                List<TransferHistoryDb.FolderTaskItem> savedItems = history.folderTaskItems(taskId);
                if (savedItems.size() != scan.sources.size()) {
                    throw new java.io.IOException("FOLDER_TASK_INVENTORY_CHANGED: file count differs");
                }
                List<String> savedDirectoryPaths = history.folderTaskDirectoryPaths(taskId);
                if (task.totalDirectories != scan.directoryCount
                        || task.emptyDirectoryCount != scan.emptyDirectoryManifest.size()
                        || !savedDirectoryPaths.equals(scan.emptyDirectoryManifest.paths())) {
                    throw new java.io.IOException("FOLDER_TASK_INVENTORY_CHANGED: directory structure differs");
                }

                List<UriTransferSource> pending = new ArrayList<>();
                int safelySkipped = 0;
                for (int i = 0; i < scan.sources.size(); i++) {
                    UriTransferSource current = scan.sources.get(i);
                    TransferRequest request = current.request();
                    TransferHistoryDb.FolderTaskItem saved = savedItems.get(i);
                    if (!saved.displayPath().equals(request.displayPath())
                            || saved.sizeBytes != request.sizeBytes
                            || !saved.mimeType.equals(request.mimeType)) {
                        throw new java.io.IOException("FOLDER_TASK_INVENTORY_CHANGED: file metadata differs at " + request.displayPath());
                    }
                    if (FolderTransferTaskState.canSkipCompletedItem(saved.status,
                            saved.lastModifiedMillis, current.lastModifiedMillis())) {
                        safelySkipped++;
                    } else {
                        pending.add(current.withTransferId(saved.transferId));
                    }
                }

                FolderDirectoryManifest directories = task.directoriesCompleted
                        ? FolderDirectoryManifest.empty() : scan.emptyDirectoryManifest;
                history.updateFolderTaskSourceUri(taskId, tree.toString());
                if (pending.isEmpty() && directories.isEmpty()) {
                    history.updateFolderTaskStatus(taskId, "COMPLETED");
                    final int skipped = safelySkipped;
                    main.post(() -> {
                        activeFolderTaskId = null;
                        selectedSources.clear();
                        selectedFolderManifest = FolderDirectoryManifest.empty();
                        selectedSourceTree = null;
                        progressText.setText("文件夹任务已完成。安全跳过 " + skipped + " 个已完成文件。");
                        refreshResumeFolderTaskButton();
                    });
                    return;
                }

                final int skipped = safelySkipped;
                main.post(() -> {
                    activeFolderTaskId = taskId;
                    selectedSourceTree = tree;
                    selectedFolderDirectoryCount = scan.directoryCount;
                    selectedSources.clear();
                    selectedSources.addAll(pending);
                    selectedFolderManifest = directories;
                    selectedFolderManifestLines = new ArrayList<>(scan.manifestLines);
                    viewFolderManifestButton.setVisibility(View.VISIBLE);
                    selectedFileText.setText("恢复任务 · 待发送 " + pending.size()
                            + " 个文件 · 安全跳过 " + skipped + " 个 · 空目录待确认 "
                            + directories.size() + " 个");
                    progressText.setText("任务已恢复到发送队列。已完成且有可靠修改时间的文件将跳过；其余文件使用原传输 ID，接收端会在授权后校验断点数据。点击搜索附近设备。");
                    refreshResumeFolderTaskButton();
                });
            } catch (Exception e) {
                String message = safeMessage(e);
                main.post(() -> {
                    progressText.setText("恢复准备失败：" + message);
                    toast("无法恢复该任务：" + message);
                });
            }
        });
    }

    private void chooseReceiveDirectory() {
        startActivityForResult(TransferPickerIntents.chooseReceiveDirectory(), REQ_DIRECTORY);
    }

    private void startDiscovery() {
        if (selectedSources.isEmpty() && selectedFolderManifest.isEmpty()) {
            toast("请先选择文件或包含目录的文件夹"); return;
        }
        if (!ensurePermissions(BluetoothPermissionPolicy.senderPermissions(), REQ_SEND_PERMISSIONS)) return;
        if (!ensureBluetoothEnabled()) return;
        stopDiscovery();
        foundDevices.clear(); deviceList.removeAllViews();
        devicesHeading.setText("正在搜索附近设备…");
        discovery = new BluetoothDiscoveryController(this, adapter);
        boolean started = discovery.start(new BluetoothDiscoveryController.Listener() {
            @Override public void onDeviceFound(BluetoothDevice device, String displayName) {
                runOnUiThread(() -> addFoundDevice(device, displayName));
            }
            @Override public void onDiscoveryFinished() { runOnUiThread(() -> devicesHeading.setText("搜索结束 · 选择一个 FileMind 接收设备")); }
            @Override public void onError(String code) { runOnUiThread(() -> { devicesHeading.setText("搜索失败：" + code); toast(code); }); }
        });
        if (!started) devicesHeading.setText("无法启动设备发现。");
        else statusText.setText("正在前台搜索附近蓝牙设备…");
    }

    private void addFoundDevice(BluetoothDevice device, String displayName) {
        String address;
        try { address = device.getAddress(); } catch (SecurityException e) { address = "device-" + foundDevices.size(); }
        if (foundDevices.containsKey(address)) return;
        foundDevices.put(address, device);
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(displayName + " · 点击连接");
        b.setOnClickListener(v -> confirmSend(device, displayName));
        deviceList.addView(b, margin(0, 2, 0, 2));
        devicesHeading.setText("发现 " + foundDevices.size() + " 台设备（对方需开启限时接收）");
    }

    private static final class BatchItem {
        final UriTransferSource source;
        final String resumeId;
        BatchItem(UriTransferSource source, String resumeId) {
            this.source = source; this.resumeId = resumeId;
        }
    }

    private void confirmSend(BluetoothDevice device, String displayName) {
        final TransferBatch plan;
        final FolderDirectoryManifest directoryManifest = selectedFolderManifest;
        final List<BatchItem> items = new ArrayList<>();
        try {
            List<TransferRequest> requests = new ArrayList<>();
            Set<String> usedResumeIds = new HashSet<>();
            for (UriTransferSource source : selectedSources) {
                TransferRequest request = source.request();
                requests.add(request);
                String resumeId = activeFolderTaskId == null
                        ? history.findInterruptedTransferId(request.displayPath(), request.sizeBytes, displayName) : null;
                if (resumeId != null && !usedResumeIds.add(resumeId)) resumeId = null;
                items.add(new BatchItem(source, resumeId));
            }
            plan = requests.isEmpty() ? null : new TransferBatch(requests);
            if (plan == null && (directoryManifest == null || directoryManifest.isEmpty())) {
                throw new IllegalArgumentException("FOLDER_HAS_NO_TRANSFERABLE_CONTENT");
            }
        } catch (RuntimeException e) {
            toast("文件夹清单无效：" + safeMessage(e));
            return;
        }

        int fileCount = plan == null ? 0 : plan.size();
        long totalBytes = plan == null ? 0L : plan.totalBytes();
        StringBuilder message = new StringBuilder();
        message.append("目标设备：").append(displayName)
                .append("\n文件数量：").append(fileCount)
                .append("\n空目录数量：").append(directoryManifest == null ? 0 : directoryManifest.size())
                .append("\n总大小：").append(formatBytes(totalBytes))
                .append("\n\n");
        int previewCount = Math.min(5, fileCount);
        for (int i = 0; i < previewCount; i++) {
            TransferRequest request = plan.get(i);
            message.append("[文件] ").append(request.displayPath())
                    .append(" · ").append(formatBytes(request.sizeBytes)).append("\n");
        }
        if (fileCount > previewCount) {
            message.append("以及另外 ").append(fileCount - previewCount).append(" 个文件…\n");
        }
        int directoryPreview = Math.min(5, directoryManifest == null ? 0 : directoryManifest.size());
        for (int i = 0; i < directoryPreview; i++) {
            message.append("[空目录] ").append(directoryManifest.paths().get(i)).append("\n");
        }
        if (directoryManifest != null && directoryManifest.size() > directoryPreview) {
            message.append("以及另外 ").append(directoryManifest.size() - directoryPreview).append(" 个空目录…\n");
        }
        message.append("\n空目录清单会先单独请求接收方同意；文件仍然逐个请求授权。")
                .append("\n只有接收方同意对应文件后，才会读取文件内容。")
                .append("\n发送期间请保持本应用在前台。");

        new AlertDialog.Builder(this)
                .setTitle(fileCount == 0 ? "确认创建空目录" : (fileCount == 1 ? "确认发送" : "确认批量发送"))
                .setMessage(message.toString())
                .setNegativeButton("取消", null)
                .setPositiveButton("开始发送", (d, w) -> {
                    boolean folderTask = selectedSourceTree != null;
                    boolean createTask = folderTask && activeFolderTaskId == null;
                    String taskId = folderTask
                            ? (createTask ? UUID.randomUUID().toString() : activeFolderTaskId) : null;
                    sendBatchTo(device, displayName, items, directoryManifest, taskId, createTask,
                            folderTask ? selectedSourceTree.toString() : null, selectedFolderDirectoryCount);
                })
                .show();
    }

    private void sendBatchTo(BluetoothDevice device, String peerName, List<BatchItem> items,
                             FolderDirectoryManifest directoryManifest, String folderTaskId,
                             boolean createFolderTask, String sourceTreeUri, int totalDirectories) {
        stopDiscovery();
        final List<UriTransferSource> queue = new ArrayList<>();
        for (BatchItem item : items) {
            queue.add(item.resumeId == null ? item.source : item.source.withTransferId(item.resumeId));
        }
        final OutgoingTransferClient client = new OutgoingTransferClient();
        final CancellationToken token = new CancellationToken();
        senderClient = client;
        senderToken = token;
        explicitSendCancel = false;
        backgroundPause = false;
        batchCancelRequested = false;
        sending = true;
        cancelButton.setEnabled(true);
        progressBar.setProgress(0);
        progressText.setText("准备通过一个蓝牙连接发送 " + queue.size() + " 个文件和 "
                + (directoryManifest == null ? 0 : directoryManifest.size()) + " 个空目录…");

        io.execute(() -> {
            final int[] completed = {0};
            final int[] failed = {0};
            final int[] processed = {0};
            final int[] currentIndex = {-1};
            final String[] lastError = {""};
            final int[] directoriesConfirmed = {0};
            final long[] lastPersistedProgress = {0L};
            boolean taskPersisted = folderTaskId == null || !createFolderTask;
            try {
                if (folderTaskId != null) {
                    if (createFolderTask) {
                        history.createFolderTask(folderTaskId, peerName, sourceTreeUri, queue,
                                directoryManifest, totalDirectories);
                        taskPersisted = true;
                    }
                    history.updateFolderTaskStatus(folderTaskId, "RUNNING");
                    if (!createFolderTask) {
                        TransferHistoryDb.FolderTaskSummary previous = history.getFolderTask(folderTaskId);
                        if (previous != null && previous.directoriesCompleted) {
                            directoriesConfirmed[0] = previous.emptyDirectoryCount;
                        }
                    }
                }

                client.sendBatch(adapter, device, queue, directoryManifest, token,
                        new OutgoingTransferClient.BatchListener() {
                    @Override public void onDirectoryManifestFinished(int requested, int done,
                                                                       String resultCode, String message) {
                        if ("COMPLETED".equals(resultCode)) {
                            directoriesConfirmed[0] = done;
                            if (folderTaskId != null) history.updateFolderDirectoriesCompleted(folderTaskId);
                        }
                    }

                    @Override public void onFileStarted(int index, int count, UriTransferSource source) {
                        currentIndex[0] = index;
                        lastPersistedProgress[0] = 0L;
                        TransferRequest request = source.request();
                        if (folderTaskId != null) {
                            history.updateFolderItemStatus(folderTaskId, request.transferId, "RUNNING");
                        }
                        main.post(() -> {
                            progressBar.setProgress(0);
                            progressText.setText("文件 " + (index + 1) + "/" + count
                                    + " · 等待接收方确认：" + request.displayPath());
                        });
                    }

                    @Override public void onFileProgress(int index, int count, long done, long total) {
                        if (folderTaskId != null
                                && (done == total || done - lastPersistedProgress[0] >= 1024L * 1024L)) {
                            try {
                                history.updateFolderItemProgress(folderTaskId,
                                        queue.get(index).request().transferId, done);
                                lastPersistedProgress[0] = done;
                            } catch (RuntimeException ignored) {
                                // Progress snapshots are advisory; receiver fsynced ACKs remain authoritative.
                            }
                        }
                        main.post(() -> {
                            updateProgress(done, total);
                            if (count > 1) {
                                progressText.setText("文件 " + (index + 1) + "/" + count
                                        + " · " + progressText.getText());
                            }
                        });
                    }

                    @Override public void onFileFinished(int index, int count, UriTransferSource source,
                                                         String resultCode, String message) {
                        TransferRequest request = source.request();
                        history.add(request.transferId, "OUT", peerName, request.displayPath(),
                                request.sizeBytes, null, resultCode, null);
                        if (folderTaskId != null) {
                            String itemStatus = "COMPLETED".equals(resultCode) ? "COMPLETED"
                                    : ("REJECTED".equals(resultCode) ? "REJECTED" : "FAILED");
                            history.updateFolderItemStatus(folderTaskId, request.transferId, itemStatus);
                        }
                        if ("COMPLETED".equals(resultCode)) completed[0]++; else failed[0]++;
                        processed[0] = index + 1;
                        currentIndex[0] = -1;
                        if (!"COMPLETED".equals(resultCode)) lastError[0] = message;
                        String resultMessage = message;
                        main.post(() -> progressText.setText("文件 " + (index + 1) + "/" + count
                                + " · " + resultCode
                                + (resultMessage == null || resultMessage.isEmpty() ? "" : " · " + resultMessage)));
                    }
                });
            } catch (Exception e) {
                String result = explicitSendCancel ? "CANCELLED"
                        : (backgroundPause ? "INTERRUPTED" : classify(e));
                lastError[0] = safeMessage(e);
                int failedIndex = currentIndex[0];
                if (failedIndex >= 0 && failedIndex < queue.size()) {
                    TransferRequest request = queue.get(failedIndex).request();
                    history.add(request.transferId, "OUT", peerName, request.displayPath(),
                            request.sizeBytes, null, result, null);
                    if (folderTaskId != null && taskPersisted) {
                        history.updateFolderItemStatus(folderTaskId, request.transferId,
                                FolderTransferTaskState.itemStatusAfterInterruption(backgroundPause, explicitSendCancel));
                    }
                    failed[0]++;
                    processed[0] = failedIndex + 1;
                    currentIndex[0] = -1;
                }
            }

            String finalTaskStatus = null;
            if (folderTaskId != null && taskPersisted) {
                boolean allComplete = history.areFolderTaskItemsComplete(folderTaskId)
                        && history.areFolderDirectoriesComplete(folderTaskId);
                finalTaskStatus = FolderTransferTaskState.taskStatusAfterRun(
                        allComplete, backgroundPause, explicitSendCancel);
                history.updateFolderTaskStatus(folderTaskId, finalTaskStatus);
            }

            final int successCount = completed[0];
            final int failedCount = failed[0];
            final int remaining = queue.size() - processed[0];
            final boolean paused = backgroundPause;
            final boolean cancelled = batchCancelRequested || explicitSendCancel;
            final String error = lastError[0];
            final int confirmedDirectories = directoriesConfirmed[0];
            final String savedTaskStatus = finalTaskStatus;
            main.post(() -> {
                sending = false;
                senderClient = null;
                senderToken = null;
                cancelButton.setEnabled(false);
                String state = paused ? "已暂停（页面离开前台）" : (cancelled ? "已停止"
                        : (successCount == 0 && failedCount == 0 && !error.isEmpty() ? "未完成" : "处理完成"));
                progressText.setText("文件夹任务" + state + "：文件成功 " + successCount
                        + "，失败 " + failedCount + "，未发送 " + remaining
                        + "，空目录已确认创建 " + confirmedDirectories
                        + (savedTaskStatus == null ? "" : " · 任务状态 " + savedTaskStatus)
                        + (error.isEmpty() ? "" : "\n最后错误：" + error));
                if (folderTaskId != null) {
                    selectedSources.clear();
                    selectedFolderManifest = FolderDirectoryManifest.empty();
                    selectedSourceTree = null;
                    selectedFolderDirectoryCount = 0;
                    activeFolderTaskId = null;
                    viewFolderManifestButton.setVisibility(View.GONE);
                    refreshResumeFolderTaskButton();
                }
                showHistory();
            });
        });
    }

    private void startReceive() {
        if (receiveTree == null) { toast("请先选择接收目录"); chooseReceiveDirectory(); return; }
        if (!ensurePermissions(BluetoothPermissionPolicy.receiverPermissions(), REQ_RECEIVE_PERMISSIONS)) return;
        if (!ensureBluetoothEnabled()) return;
        if (receiverStarting || receiverServer != null) { toast("接收模式已经开启"); return; }
        receiverStarting = true;
        startActivityForResult(BluetoothVisibility.createUserApprovalIntent(BluetoothVisibility.DEFAULT_SECONDS), REQ_DISCOVERABLE);
    }

    private void activateReceiver(int grantedSeconds) {
        if (grantedSeconds <= 0) {
            receiverStarting = false; statusText.setText("你没有开启设备可见性，接收服务未启动。"); return;
        }
        ReceiverConsentGate gate = new ReceiverConsentGate((request, resumeOffset, decision) -> runOnUiThread(() -> {
            incomingRequest = request;
            if (decision.isResolved() || isFinishing() || isDestroyed()) { decision.reject(); return; }
            AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle("收到文件请求")
                    .setMessage("来自：" + incomingPeer + "\n文件：" + request.fileName
                            + (request.relativePath.isEmpty() ? "" : "\n相对文件夹：" + request.relativePath)
                            + "\n类型：" + request.mimeType
                            + "\n大小：" + formatBytes(request.sizeBytes)
                            + (resumeOffset > 0 ? "\n可续传：" + formatBytes(resumeOffset) : "")
                            + "\n\n只有点击同意才会接收文件内容。")
                    .setCancelable(false)
                    .setNegativeButton("拒绝", (d, w) -> decision.reject())
                    .setPositiveButton("同意接收", (d, w) -> decision.accept())
                    .setOnCancelListener(d -> decision.reject())
                    .create();
            decision.setOnExpired(() -> main.post(() -> {
                if (dialog.isShowing()) dialog.dismiss();
            }));
            if (!decision.isResolved() && !isFinishing() && !isDestroyed()) dialog.show();
        }), (manifest, decision) -> runOnUiThread(() -> {
            if (decision.isResolved() || isFinishing() || isDestroyed()) { decision.reject(); return; }
            StringBuilder listing = new StringBuilder();
            for (String pathValue : manifest.paths()) {
                listing.append("📁 ").append(pathValue).append("\n");
            }
            ScrollView directoryScroll = new ScrollView(this);
            TextView directoryText = text(listing.toString(), 14, 0xFF334155, false);
            directoryText.setPadding(dp(18), dp(10), dp(18), dp(10));
            directoryScroll.addView(directoryText);
            LinearLayout directoryContent = new LinearLayout(this);
            directoryContent.setOrientation(LinearLayout.VERTICAL);
            TextView explanation = text("发送方请求在你选择的接收目录下创建以下目录。不会写入文件内容；后续文件仍需逐个同意。",
                    14, 0xFF334155, false);
            explanation.setPadding(dp(18), dp(10), dp(18), dp(8));
            directoryContent.addView(explanation);
            directoryContent.addView(directoryScroll, new LinearLayout.LayoutParams(-1, dp(260)));
            AlertDialog directoryDialog = new AlertDialog.Builder(this)
                    .setTitle("收到空目录清单 · " + manifest.size() + " 个目录")
                    .setView(directoryContent)
                    .setCancelable(false)
                    .setNegativeButton("拒绝", (d, w) -> decision.reject())
                    .setPositiveButton("同意创建", (d, w) -> decision.accept())
                    .setOnCancelListener(d -> decision.reject())
                    .create();
            decision.setOnExpired(() -> main.post(() -> {
                if (directoryDialog.isShowing()) directoryDialog.dismiss();
            }));
            if (!decision.isResolved() && !isFinishing() && !isDestroyed()) directoryDialog.show();
        }));
        IncomingTransferServer.Listener listener = new IncomingTransferServer.Listener() {
            @Override public void onSessionStarted(String peerLabel) {
                incomingPeer = peerLabel;
                main.post(() -> {
                    progressText.setText("收到来自 " + peerLabel + " 的请求，等待你确认…");
                    cancelButton.setEnabled(true);
                });
            }
            @Override public void onSessionFinished(String resultCode) {
                TransferRequest req = incomingRequest;
                if (req != null) history.add(req.transferId, "IN", incomingPeer, req.displayPath(),
                        req.sizeBytes, null, resultCode, "");
                incomingRequest = null;
                main.post(() -> {
                    progressText.setText("接收结果：" + resultCode);
                    cancelButton.setEnabled(sending);
                    showHistory();
                    // Once an expired visibility window's last accepted session ends, release
                    // the receiver object so the user can explicitly open a fresh window.
                    IncomingTransferServer server = receiverServer;
                    if (server != null && !server.isAccepting() && !server.isSessionActive()) {
                        server.close();
                        if (receiverServer == server) receiverServer = null;
                        stopReceiveButton.setEnabled(false);
                        statusText.setText("传输已结束，限时可见窗口已关闭。再次接收需要重新开启。");
                    }
                });
            }
            @Override public void onProgress(long transferred, long total) {
                main.post(() -> updateProgress(transferred, total));
            }
            @Override public void onError(String code, Throwable error) {
                main.post(() -> { progressText.setText("接收错误：" + code); toast(code); });
            }
            @Override public void onSessionIdle() {
                main.post(() -> {
                    cancelButton.setEnabled(sending);
                    IncomingTransferServer server = receiverServer;
                    if (server != null && !server.isAccepting() && !server.isSessionActive()) {
                        server.close();
                        if (receiverServer == server) receiverServer = null;
                        stopReceiveButton.setEnabled(false);
                        statusText.setText("限时接收窗口已结束。再次接收需要重新开启可见性。");
                    }
                });
            }
        };
        try {
            IncomingTransferServer startedServer = new IncomingTransferServer(adapter, new File(getFilesDir(), "nearby-incoming"),
                    gate, gate, new SafDirectoryWriter(getContentResolver(), receiveTree), listener);
            receiverServer = startedServer;
            startedServer.startForVisibility(grantedSeconds);
            receiverStarting = false;
            stopReceiveButton.setEnabled(true);
            statusText.setText("接收模式已开启 · 系统授权 " + grantedSeconds + " 秒 · 仅当前前台页面接收");
            progressText.setText("等待附近设备发送请求…");
            main.postDelayed(() -> {
                // A previous visibility timer must never clear a newer receiver instance.
                // Expiry stops discovery/listening for new peers, but an accepted transfer continues.
                if (receiverServer == startedServer) {
                    startedServer.expireVisibility();
                    statusText.setText("限时可见窗口已结束；已建立的传输会继续完成，不再接受新连接。");
                    if (!startedServer.isSessionActive()) {
                        startedServer.close();
                        receiverServer = null;
                        stopReceiveButton.setEnabled(false);
                        statusText.setText("限时接收窗口已结束。再次接收需要重新开启可见性。");
                    }
                }
            }, grantedSeconds * 1000L);
        } catch (Exception e) {
            receiverStarting = false; receiverServer = null;
            statusText.setText("接收服务启动失败：" + safeMessage(e));
            toast("接收服务启动失败");
        }
    }

    private void stopReceiveMode() {
        if (receiverServer != null) receiverServer.close();
        receiverServer = null; receiverStarting = false;
        stopReceiveButton.setEnabled(false);
        statusText.setText("接收模式已关闭 · 设备恢复默认不可见状态");
    }

    private void cancelCurrentTransfer() {
        if (sending) {
            explicitSendCancel = true;
            batchCancelRequested = true;
            CancellationToken token = senderToken;
            if (token != null) token.cancel();
            OutgoingTransferClient client = senderClient;
            if (client != null) client.cancel();
            progressText.setText("已请求停止批量发送…");
        } else if (receiverServer != null) {
            receiverServer.cancelActive();
            progressText.setText("已请求取消当前接收…");
        }
        cancelButton.setEnabled(false);
    }

    private void updateProgress(long done, long total) {
        int percent = total <= 0 ? 0 : (int) Math.min(1000, (done * 1000L) / total);
        progressBar.setProgress(percent);
        progressText.setText(formatBytes(done) + " / " + formatBytes(total) + " · "
                + (total <= 0 ? 0 : (done * 100 / total)) + "%");
    }

    private void showHistory() {
        StringBuilder out = new StringBuilder();
        try (Cursor c = history.recent(30)) {
            while (c.moveToNext()) {
                String direction = c.getString(1);
                String peer = c.getString(2);
                String name = c.getString(3);
                long size = c.getLong(4);
                String state = c.getString(6);
                long when = c.getLong(7);
                out.append("IN".equals(direction) ? "↓ " : "↑ ")
                        .append(name).append(" · ").append(formatBytes(size)).append("\n")
                        .append(state).append(" · ").append(peer == null ? "" : peer).append(" · ")
                        .append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(when)))
                        .append("\n\n");
            }
        } catch (Exception e) { out.append("读取记录失败：").append(safeMessage(e)); }
        historyText.setText(out.length() == 0 ? "暂无记录。" : out.toString().trim());
        refreshResumeFolderTaskButton();
    }

    private void stopDiscovery() {
        if (discovery != null) { discovery.stop(); discovery = null; }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null) {
            selectedSources.clear();
            selectedSourceTree = null;
            activeFolderTaskId = null;
            selectedFolderDirectoryCount = 0;
            selectedFolderManifest = FolderDirectoryManifest.empty();
            selectedFolderManifestLines.clear();
            viewFolderManifestButton.setVisibility(View.GONE);
            List<Uri> uris = TransferPickerIntents.selectedUris(data);
            if (uris.isEmpty()) { toast("没有选择文件"); return; }
            if (uris.size() > TransferBatch.MAX_FILES) {
                toast("一次最多选择 " + TransferBatch.MAX_FILES + " 个文件；本次选择了 " + uris.size() + " 个。");
                return;
            }
            TransferPickerIntents.persistReadGrants(getContentResolver(), data);
            io.execute(() -> {
                try {
                    List<UriTransferSource> prepared = new ArrayList<>();
                    List<TransferRequest> requests = new ArrayList<>();
                    for (Uri uri : uris) {
                        UriTransferSource source = UriTransferSource.prepare(this, uri);
                        prepared.add(source);
                        requests.add(source.request());
                    }
                    TransferBatch plan = new TransferBatch(requests);
                    main.post(() -> {
                        selectedSources.clear();
                        selectedSources.addAll(prepared);
                        selectedSourceTree = null;
                        activeFolderTaskId = null;
                        selectedFolderDirectoryCount = 0;
                        selectedFolderManifest = FolderDirectoryManifest.empty();
                        selectedFolderManifestLines.clear();
                        viewFolderManifestButton.setVisibility(View.GONE);
                        selectedFileText.setText(plan.size() + " 个文件 · 总计 " + formatBytes(plan.totalBytes()));
                        progressText.setText("文件列表已准备。点击搜索附近设备。");
                    });
                } catch (Exception e) {
                    main.post(() -> toast("文件列表准备失败，未更新选择：" + safeMessage(e)));
                }
            });
        } else if (requestCode == REQ_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            TransferPickerIntents.persistReadGrant(getContentResolver(), data);
            if (pendingResumeTaskId != null) {
                String taskId = pendingResumeTaskId;
                pendingResumeTaskId = null;
                prepareFolderTaskResume(taskId, tree);
                return;
            }
            selectedSourceTree = null;
            activeFolderTaskId = null;
            selectedFolderDirectoryCount = 0;
            selectedSources.clear();
            selectedFolderManifest = FolderDirectoryManifest.empty();
            selectedFolderManifestLines.clear();
            viewFolderManifestButton.setVisibility(View.GONE);
            selectedFileText.setText("正在扫描新文件夹…");
            progressText.setText("正在递归扫描文件夹元数据…");
            io.execute(() -> {
                try {
                    SafFolderScanner.ScanResult result = SafFolderScanner.scan(this, tree);
                    main.post(() -> {
                        selectedSources.clear();
                        selectedSources.addAll(result.sources);
                        selectedSourceTree = tree;
                        activeFolderTaskId = null;
                        selectedFolderDirectoryCount = result.directoryCount;
                        selectedFolderManifest = result.emptyDirectoryManifest;
                        selectedFolderManifestLines = new ArrayList<>(result.manifestLines);
                        viewFolderManifestButton.setVisibility(View.VISIBLE);
                        selectedFileText.setText("文件夹扫描完成 · 文件 " + result.sources.size()
                                + " · 目录 " + result.directoryCount
                                + " · 空目录 " + result.emptyDirectoryManifest.size()
                                + " · 总计 " + formatBytes(result.totalBytes));
                        progressText.setText("完整清单已生成。空目录将在接收方单独同意后创建；文件仍逐个授权。尚未读取文件内容。点击搜索附近设备。");
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        progressText.setText("文件夹扫描失败：" + safeMessage(e));
                        toast("文件夹扫描失败：" + safeMessage(e));
                    });
                }
            });
        } else if (requestCode == REQ_FOLDER) {
            pendingResumeTaskId = null;
        } else if (requestCode == REQ_DIRECTORY && resultCode == RESULT_OK && data != null && data.getData() != null) {
            receiveTree = data.getData();
            TransferPickerIntents.persistReadGrant(getContentResolver(), data);
            getSharedPreferences("filemind", MODE_PRIVATE).edit().putString("receive_tree", receiveTree.toString()).apply();
            toast("接收目录已保存");
        } else if (requestCode == REQ_DISCOVERABLE) {
            activateReceiver(resultCode);
        } else if (requestCode == REQ_ENABLE_BT) {
            updateBluetoothStatus();
            if (resultCode == RESULT_OK) toast("蓝牙已开启，请重新点击操作按钮");
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0;
        for (int result : grantResults) if (result != PackageManager.PERMISSION_GRANTED) granted = false;
        if (granted) toast("权限已授权，请重新点击刚才的操作");
        else toast("权限未授权；对应蓝牙功能不会启动");
        updateBluetoothStatus();
    }

    @Override protected void onStop() {
        super.onStop();
        stopDiscovery();
        if (sending) {
            // A batch can be between files with no active socket. Mark the whole queue paused
            // even in that gap so the next item never starts after the Activity leaves foreground.
            backgroundPause = true;
            CancellationToken token = senderToken;
            if (token != null) token.cancel();
            OutgoingTransferClient client = senderClient;
            if (client != null) client.pauseForBackground();
        }
        if (receiverServer != null) {
            receiverServer.close(); receiverServer = null;
            main.post(() -> { stopReceiveButton.setEnabled(false); statusText.setText("页面离开前台，接收服务已停止。"); });
        }
    }

    @Override protected void onDestroy() {
        stopDiscovery();
        if (receiverServer != null) receiverServer.close();
        if (history != null) history.close();
        io.shutdownNow();
        super.onDestroy();
    }

    private String classify(Exception e) {
        String m = safeMessage(e).toUpperCase(Locale.ROOT);
        if (m.contains("REJECT")) return "REJECTED";
        if (m.contains("CANCEL")) return "CANCELLED";
        if (m.contains("PERMISSION")) return "PERMISSION_DENIED";
        if (m.contains("STORAGE")) return "STORAGE_INSUFFICIENT";
        if (m.contains("HASH") || m.contains("CHECKSUM")) return "CHECKSUM_FAILED";
        if (m.contains("SOURCE")) return "SOURCE_UNAVAILABLE";
        if (m.contains("PAIR") || m.contains("AUTHENTICATION") || m.contains("BOND")) return "PAIRING_FAILED";
        return "INTERRUPTED";
    }

    private String safeMessage(Throwable e) {
        String m = e == null ? "unknown" : e.getMessage();
        return m == null || m.trim().isEmpty() ? e.getClass().getSimpleName() : m;
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double value = bytes; String[] units = {"B", "KB", "MB", "GB", "TB"}; int i = 0;
        while (value >= 1024 && i < units.length - 1) { value /= 1024; i++; }
        return String.format(Locale.ROOT, "%.1f %s", value, units[i]);
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
