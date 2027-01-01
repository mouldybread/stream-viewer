package androidx.media3.exoplayer.rtsp;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class RtpBacklogTest {
  @Test
  public void tracksAndPartialReadsCountOnlyUnreadBytes() throws Exception {
    RtpBacklog source = new RtpBacklog();
    RtpBacklog.Queue q = source.track();
    q.offer(new byte[] {1, 2}, System.nanoTime() - 100000000L);
    source.track().offer(new byte[] {3}, System.nanoTime());
    byte[] dst = new byte[2];
    assertEquals(1, q.read(dst, 0, 1, 20));
    assertEquals(2, source.snapshot().bytes);
    assertEquals(2, source.snapshot().packets);
    assertTrue(source.snapshot().ageMs >= 100);
    assertEquals(1, q.read(dst, 1, 1, 20));
    assertArrayEquals(new byte[] {1, 2}, dst);
    assertEquals(1, source.snapshot().bytes);
    source.close();
    assertEquals(0, source.snapshot().packets);
  }

  @Test
  public void bytePacketAndTimeLimitsTerminateInsteadOfSkippingSlices() throws Exception {
    RtpBacklog source = new RtpBacklog();
    RtpBacklog.Queue bytes = source.track();
    RtpBacklog.Queue age = source.track();
    RtpBacklog.Queue depth = source.track();
    long now = System.nanoTime();
    bytes.offer(new byte[RtpBacklog.Queue.MAX_BYTES + 1], now);
    age.offer(new byte[1], now - RtpBacklog.Queue.MAX_NS - 1);
    for (int i = 0; i <= RtpBacklog.Queue.MAX_PACKETS; i++) depth.offer(new byte[1], now);
    for (RtpBacklog.Queue q : new RtpBacklog.Queue[] {bytes, age, depth}) {
      assertThrows(IOException.class, () -> q.read(new byte[1], 0, 1, 100));
      q.offer(new byte[1], now);
    }
    assertEquals(3, source.snapshot().overflows);
    assertEquals(0, source.snapshot().bytes);
  }

  @Test
  public void closingWakesReadersAndRejectsLatePackets() throws Exception {
    RtpBacklog source = new RtpBacklog();
    RtpBacklog.Queue q = source.track();
    FutureTask<Integer> read = new FutureTask<>(() -> q.read(new byte[1], 0, 1, 30000));
    new Thread(read).start();
    source.close();
    q.offer(new byte[1], System.nanoTime());
    assertEquals(-1, read.get(1, TimeUnit.SECONDS).intValue());
    assertEquals(-1, source.track().read(new byte[1], 0, 1, 100));
  }
}
