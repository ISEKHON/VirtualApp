package io.virtualapp.camera;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

public final class VideoFrameFeeder {

    private final String videoPath;
    private final Surface outputSurface;

    private HandlerThread decodeThread;
    private Handler decodeHandler;
    private MediaExtractor extractor;
    private MediaCodec codec;
    private volatile boolean running = false;

    public VideoFrameFeeder(String videoPath, Surface outputSurface) {
        this.videoPath = videoPath;
        this.outputSurface = outputSurface;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        decodeThread = new HandlerThread("CodeOrbitVideoFeeder");
        decodeThread.start();
        decodeHandler = new Handler(decodeThread.getLooper());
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
                return;
            }

            extractor.selectTrack(videoTrack);
            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, outputSurface, null, 0);
            codec.start();

            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            long startMs = System.currentTimeMillis();

            while (running) {
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex >= 0) {
                        ByteBuffer inputBuffer = codec.getInputBuffer(inputIndex);
                        int sampleSize = extractor.readSampleData(inputBuffer, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            );
                            inputDone = true;
                        } else {
                            long presentationTimeUs = extractor.getSampleTime();
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, presentationTimeUs, 0);
                            extractor.advance();
                        }
                    }
                }

                int outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000);
                if (outputIndex >= 0) {
                    long sleepMs = (bufferInfo.presentationTimeUs / 1000L)
                            - (System.currentTimeMillis() - startMs);
                    if (sleepMs > 0 && sleepMs < 1000) {
                        try {
                            Thread.sleep(sleepMs);
                        } catch (InterruptedException ignored) {
                        }
                    }

                    boolean render = bufferInfo.size > 0;
                    codec.releaseOutputBuffer(outputIndex, render);

                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        codec.flush();
                        inputDone = false;
                        startMs = System.currentTimeMillis();
                    }
                }
            }
        } catch (IOException | IllegalStateException ignored) {
        } finally {
            releaseResources();
        }
    }

    public void stop() {
        running = false;
        if (decodeHandler != null) {
            decodeHandler.removeCallbacksAndMessages(null);
        }
        if (decodeThread != null) {
            decodeThread.quitSafely();
            decodeThread = null;
        }
        releaseResources();
    }

    private void releaseResources() {
        if (codec != null) {
            try {
                codec.stop();
                codec.release();
            } catch (IllegalStateException ignored) {
            }
            codec = null;
        }
        if (extractor != null) {
            try {
                extractor.release();
            } catch (RuntimeException ignored) {
            }
            extractor = null;
        }
    }
}
