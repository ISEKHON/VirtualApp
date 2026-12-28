package io.virtualapp.camera;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

public final class VideoFrameFeeder {

    private static final String TAG = "CodeOrbitVideoFeeder";
    private static final long CODEC_TIMEOUT_US = 10_000L;

    private final String videoPath;
    private final Surface outputSurface;

    private volatile HandlerThread decodeThread;
    private volatile Handler decodeHandler;
    private MediaExtractor extractor;
    private MediaCodec codec;
    private volatile boolean running;

    public VideoFrameFeeder(String videoPath, Surface outputSurface) {
        this.videoPath = videoPath;
        this.outputSurface = outputSurface;
    }

    public synchronized void start() {
        if (running || decodeThread != null) {
            return;
        }
        if (videoPath == null || videoPath.trim().isEmpty()
                || outputSurface == null || !outputSurface.isValid()) {
            throw new IllegalArgumentException("A readable video path and valid output Surface are required");
        }

        running = true;
        HandlerThread thread = new HandlerThread("CodeOrbitVideoFeeder");
        decodeThread = thread;
        thread.start();
        decodeHandler = new Handler(thread.getLooper());
        decodeHandler.post(this::decodeLoop);
    }

    private void decodeLoop() {
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(videoPath);

            int videoTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat trackFormat = extractor.getTrackFormat(i);
                String mime = trackFormat.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    videoTrack = i;
                    format = trackFormat;
                    break;
                }
            }

            if (videoTrack < 0 || format == null) {
                Log.e(TAG, "No video track found: " + videoPath);
                return;
            }

            extractor.selectTrack(videoTrack);
            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, outputSurface, null, 0);
            codec.start();

            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            long playbackStartMs = System.currentTimeMillis();
            long firstPresentationTimeUs = -1L;

            while (running) {
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inputIndex >= 0) {
                        ByteBuffer inputBuffer = codec.getInputBuffer(inputIndex);
                        if (inputBuffer == null) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                            continue;
                        }
                        inputBuffer.clear();
                        int sampleSize = extractor.readSampleData(inputBuffer, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long presentationTimeUs = extractor.getSampleTime();
                            codec.queueInputBuffer(inputIndex, 0, sampleSize,
                                    presentationTimeUs, 0);
                            extractor.advance();
                        }
                    }
                }

                int outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US);
                if (outputIndex >= 0) {
                    if (firstPresentationTimeUs < 0 && bufferInfo.size > 0) {
                        firstPresentationTimeUs = bufferInfo.presentationTimeUs;
                        playbackStartMs = System.currentTimeMillis();
                    }

                    if (bufferInfo.size > 0 && firstPresentationTimeUs >= 0) {
                        long frameElapsedMs =
                                (bufferInfo.presentationTimeUs - firstPresentationTimeUs) / 1000L;
                        long sleepMs = frameElapsedMs -
                                (System.currentTimeMillis() - playbackStartMs);
                        if (sleepMs > 0) {
                            try {
                                Thread.sleep(Math.min(sleepMs, 250L));
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                if (!running) {
                                    break;
                                }
                            }
                        }
                    }

                    boolean render = running && bufferInfo.size > 0;
                    codec.releaseOutputBuffer(outputIndex, render);

                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        codec.flush();
                        inputDone = false;
                        firstPresentationTimeUs = -1L;
                        playbackStartMs = System.currentTimeMillis();
                    }
                }
            }
        } catch (IOException | IllegalStateException | SecurityException error) {
            Log.e(TAG, "Video decoding stopped", error);
        } catch (RuntimeException error) {
            Log.e(TAG, "Unexpected video decoder failure", error);
        } finally {
            releaseResources();
            synchronized (this) {
                running = false;
                decodeHandler = null;
                decodeThread = null;
            }
        }
    }

    /**
     * Requests a clean stop. Codec and extractor are released only by the
     * decoder thread in its finally block, avoiding concurrent MediaCodec use.
     */
    public void stop() {
        running = false;
        Handler handler = decodeHandler;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }

        HandlerThread thread = decodeThread;
        if (thread != null) {
            thread.quitSafely();
            if (Thread.currentThread() != thread) {
                try {
                    thread.join(2_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                if (thread.isAlive()) {
                    thread.interrupt();
                }
            }
        }
    }

    private void releaseResources() {
        MediaCodec activeCodec = codec;
        codec = null;
        if (activeCodec != null) {
            try {
                activeCodec.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                activeCodec.release();
            } catch (RuntimeException ignored) {
            }
        }

        MediaExtractor activeExtractor = extractor;
        extractor = null;
        if (activeExtractor != null) {
            try {
                activeExtractor.release();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
