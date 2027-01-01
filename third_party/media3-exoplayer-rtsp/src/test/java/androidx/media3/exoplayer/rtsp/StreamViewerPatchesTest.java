/*
 * Tests for the Stream Viewer patches in this module (see README.md). Plain JUnit: the classes
 * under test use no Android APIs.
 */
package androidx.media3.exoplayer.rtsp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class StreamViewerPatchesTest {

  @Test
  public void bufferedSeekDoesNotPinBufferPositionOrTouchDisabledAudio() {
    assertEquals(
        androidx.media3.common.C.TIME_UNSET,
        RtspMediaPeriod.BufferedSeek.request(
            450000, 2, i -> i == 0, i -> {
              assertEquals(1, i);
              return true;
            }));
  }

  @Test
  public void missingSelectedSamplesStillRequestPlay() {
    assertEquals(450000, RtspMediaPeriod.BufferedSeek.request(450000, 2, i -> false, i -> i == 0));
  }

  private static RtpPacket packet(int sequenceNumber) {
    return new RtpPacket.Builder()
        .setSequenceNumber(sequenceNumber)
        .setTimestamp(sequenceNumber)
        .setPayloadData(new byte[] {1})
        .build();
  }

  /** androidx/media#3621: packet 0 after 65535 was dropped at every wrap. */
  @Test
  public void sequenceWrapKeepsEveryPacketInOrder() {
    RtpPacketReorderingQueue queue = new RtpPacketReorderingQueue();
    int[] sequence = {65533, 65534, 65535, 0, 1, 2};
    for (int i = 0; i < sequence.length; i++) {
      assertTrue("packet " + sequence[i] + " accepted", queue.offer(packet(sequence[i]), i));
      RtpPacket out = queue.poll(/* cutoffTimestampMs= */ -1);
      assertEquals(sequence[i], out.sequenceNumber);
    }
    assertNull(queue.poll(/* cutoffTimestampMs= */ -1));
  }

  @Test
  public void packetsReorderedAcrossTheWrapComeOutInOrder() {
    RtpPacketReorderingQueue queue = new RtpPacketReorderingQueue();
    queue.offer(packet(65534), 0);
    assertEquals(65534, queue.poll(-1).sequenceNumber);
    // 0 arrives before 65535.
    assertTrue(queue.offer(packet(0), 1));
    assertNull("0 waits for 65535", queue.poll(-1));
    assertTrue(queue.offer(packet(65535), 2));
    assertEquals(65535, queue.poll(-1).sequenceNumber);
    assertEquals(0, queue.poll(-1).sequenceNumber);
  }
}
