/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamebar;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/**
 * Stores one recording. Rows are appended to a file on a serial executor and kept until the
 * recording is discarded or replaced, so they survive a restart of the process.
 */
final class CaptureRecorder {

    interface Listener {
        void onStateChanged();

        /** Rows couldn't be saved; capture is stopped. */
        void onStorageFailure();

        void onError(String message, IOException e);
    }

    enum ExportStatus { SUCCESS, EMPTY, FAILED }

    // Bounds only the acceptance of new rows; stop and export always run.
    static final int MAX_PENDING_ROWS = 600;

    private static final long SYNC_INTERVAL_NANOS = 10_000_000_000L;
    private static final byte[] HEADER = csvLine("DateTime", "PackageName", "FPS",
            "Battery_Temp", "CPU_Usage", "CPU_Temp", "GPU_Usage", "GPU_Clock", "GPU_Temp");

    private final File mDataFile;
    // How many bytes of mDataFile have been exported.
    private final File mExportedFile;
    private final Executor mExecutor;
    private final Listener mListener;

    // Guarded by this; they describe the current recording.
    private int mRecording;
    private boolean mCapturing;
    private long mSavedBytes;
    private long mExportedBytes;
    private int mPendingRows;

    // Confined to mExecutor; they describe the recording held by mDataFile.
    private final ByteArrayOutputStream mUnwritten = new ByteArrayOutputStream();
    private int mUnwrittenRows;
    private int mFileRecording;
    private long mFileBytes;
    private long mLastSyncNanos = System.nanoTime();

    CaptureRecorder(File dir, Executor executor, Listener listener) {
        mDataFile = new File(dir, "capture.csv");
        mExportedFile = new File(dir, "capture.exported");
        mExecutor = executor;
        mListener = listener;
        mSavedBytes = mDataFile.length();
        mExportedBytes = Math.min(readExportedBytes(), mSavedBytes);
        executor.execute(this::recover);
    }

    synchronized boolean isCapturing() {
        return mCapturing;
    }

    synchronized boolean hasData() {
        return mSavedBytes > 0 || mPendingRows > 0;
    }

    synchronized boolean hasUnexportedData() {
        return mSavedBytes > mExportedBytes || mPendingRows > 0;
    }

    /** Returns false if already capturing or the previous recording hasn't been exported. */
    boolean start() throws IOException {
        synchronized (this) {
            if (mCapturing || hasUnexportedData()) return false;
            File dir = mDataFile.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("Cannot create " + dir);
            }
            replaceRecording();
            mCapturing = true;
        }
        mListener.onStateChanged();
        return true;
    }

    void stop() {
        synchronized (this) {
            if (!mCapturing) return;
            mCapturing = false;
            mExecutor.execute(() -> {
                if (!flush(true)) mListener.onStorageFailure();
            });
        }
        mListener.onStateChanged();
    }

    /** Deletes a stopped recording. */
    void discard() {
        synchronized (this) {
            if (mCapturing || !hasData()) return;
            replaceRecording();
        }
        mListener.onStateChanged();
    }

    void add(String... columns) {
        boolean first = false;
        boolean full = false;
        synchronized (this) {
            if (!mCapturing) return;
            if (mPendingRows >= MAX_PENDING_ROWS) {
                full = true;
                mCapturing = false;
                mExecutor.execute(() -> flush(true));
            } else {
                first = !hasData();
                mPendingRows++;
                byte[] line = csvLine(columns);
                mExecutor.execute(() -> {
                    mUnwritten.write(line, 0, line.length);
                    mUnwrittenRows++;
                    flush(false);
                });
            }
        }
        if (full) mListener.onStorageFailure();
        if (full || first) mListener.onStateChanged();
    }

    /** Writes the rows accepted before this call to a new file in {@code dir}. */
    synchronized void export(File dir, BiConsumer<ExportStatus, File> callback) {
        int recording = mRecording;
        mExecutor.execute(() -> writeExport(dir, recording, callback));
    }

    private void writeExport(File dir, int recording, BiConsumer<ExportStatus, File> callback) {
        if (!flush(true)) {
            callback.accept(ExportStatus.FAILED, null);
            return;
        }
        if (mFileBytes == 0) {
            callback.accept(ExportStatus.EMPTY, null);
            return;
        }
        File temp = null;
        File target = null;
        try {
            temp = File.createTempFile(".GameBar_log_", ".tmp", dir);
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(HEADER);
                Files.copy(mDataFile.toPath(), out);
                out.getFD().sync();
            }
            target = createNewExportFile(dir);
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            mListener.onError("Cannot export the recording", e);
            if (temp != null) temp.delete();
            if (target != null) target.delete();
            callback.accept(ExportStatus.FAILED, null);
            return;
        }
        markExported(recording, mFileBytes);
        callback.accept(ExportStatus.SUCCESS, target);
    }

    private static File createNewExportFile(File dir) throws IOException {
        String name = "GameBar_log_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        File file = new File(dir, name + ".csv");
        for (int i = 1; !file.createNewFile(); i++) {
            file = new File(dir, name + "_" + i + ".csv");
        }
        return file;
    }

    private void markExported(int recording, long bytes) {
        File temp = new File(mExportedFile.getPath() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(Long.toString(bytes).getBytes(StandardCharsets.US_ASCII));
                out.getFD().sync();
            }
            Files.move(temp.toPath(), mExportedFile.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // After a restart the recording then counts as not exported.
            mListener.onError("Cannot remember the export", e);
        }
        synchronized (this) {
            if (recording != mRecording) return;
            mExportedBytes = bytes;
        }
        mListener.onStateChanged();
    }

    private long readExportedBytes() {
        try {
            return Long.parseLong(new String(Files.readAllBytes(mExportedFile.toPath()),
                    StandardCharsets.US_ASCII));
        } catch (IOException | NumberFormatException e) {
            return 0; // Nothing is known to be exported.
        }
    }

    private void replaceRecording() {
        int recording = ++mRecording;
        mSavedBytes = 0;
        mExportedBytes = 0;
        mPendingRows = 0;
        mExecutor.execute(() -> {
            mFileRecording = recording;
            mFileBytes = 0;
            mUnwritten.reset();
            mUnwrittenRows = 0;
            // The marker goes first: a leftover data file then counts as not exported.
            mExportedFile.delete();
            mDataFile.delete();
        });
    }

    /** Appends the unwritten rows. Returns false if they are still unwritten. */
    private boolean flush(boolean sync) {
        if (mUnwrittenRows == 0 && (!sync || !mDataFile.exists())) return true;
        long length;
        try (RandomAccessFile file = new RandomAccessFile(mDataFile, "rw")) {
            // Drops what a failed write may have left behind.
            if (file.length() > mFileBytes) file.setLength(mFileBytes);
            file.seek(file.length());
            file.write(mUnwritten.toByteArray());
            if (sync || System.nanoTime() - mLastSyncNanos >= SYNC_INTERVAL_NANOS) {
                file.getFD().sync();
                mLastSyncNanos = System.nanoTime();
            }
            length = file.length();
        } catch (IOException e) {
            onWriteFailed(e);
            return false;
        }
        int rows = mUnwrittenRows;
        mFileBytes = length;
        mUnwritten.reset();
        mUnwrittenRows = 0;
        synchronized (this) {
            if (mFileRecording == mRecording) {
                mSavedBytes = length;
                mPendingRows -= rows;
            }
        }
        return true;
    }

    private void onWriteFailed(IOException e) {
        mListener.onError("Cannot save the recording", e);
        synchronized (this) {
            if (!mCapturing || mFileRecording != mRecording) return;
            mCapturing = false;
        }
        mListener.onStorageFailure();
        mListener.onStateChanged();
    }

    // A write cut short by a crash may leave a partial row at the end.
    private void recover() {
        if (!mDataFile.exists()) return;
        try (RandomAccessFile file = new RandomAccessFile(mDataFile, "rw")) {
            long end = completeRowsLength(mDataFile);
            if (end < file.length()) file.setLength(end);
            mFileBytes = end;
        } catch (IOException e) {
            mListener.onError("Cannot check the saved recording", e);
            mFileBytes = mDataFile.length();
        }
        synchronized (this) {
            if (mFileRecording != mRecording) return;
            mSavedBytes = mFileBytes;
            mExportedBytes = Math.min(mExportedBytes, mFileBytes);
        }
        mListener.onStateChanged();
    }

    private static long completeRowsLength(File file) throws IOException {
        long complete = 0;
        long position = 0;
        boolean quoted = false;
        byte[] buffer = new byte[8192];
        try (InputStream in = new FileInputStream(file)) {
            for (int n; (n = in.read(buffer)) > 0; ) {
                for (int i = 0; i < n; i++) {
                    position++;
                    if (buffer[i] == '"') {
                        quoted = !quoted;
                    } else if (buffer[i] == '\n' && !quoted) {
                        complete = position;
                    }
                }
            }
        }
        return complete;
    }

    private static byte[] csvLine(String... columns) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < columns.length; i++) {
            if (i > 0) line.append(',');
            String value = columns[i];
            if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                    && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
                line.append(value);
            } else {
                line.append('"').append(value.replace("\"", "\"\"")).append('"');
            }
        }
        return line.append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }
}
