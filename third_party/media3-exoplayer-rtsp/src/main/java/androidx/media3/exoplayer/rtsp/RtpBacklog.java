// Stream Viewer patch. Licensed under the Apache License, Version 2.0.
package androidx.media3.exoplayer.rtsp;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

/** One per RTSP source. A snapshot sums the track queues, without retaining packet data. */
public final class RtpBacklog implements AutoCloseable {
  private final ArrayList<Queue> tracks = new ArrayList<>();
  private boolean closed;

  public static final class Snapshot {
    public int packets;
    public int bytes;
    public long ageMs;
    public int overflows;
  }

  synchronized Queue track() {
    Queue queue = new Queue();
    if (closed) queue.close();
    else tracks.add(queue);
    return queue;
  }

  public synchronized Snapshot snapshot() {
    Snapshot out = new Snapshot();
    long now = System.nanoTime();
    for (Queue track : tracks) track.addTo(out, now);
    return out;
  }

  @Override
  public synchronized void close() {
    closed = true;
    for (Queue track : tracks) track.close();
    tracks.clear();
  }

  private static final class Packet {
    final byte[] data;
    final long at;
    int offset;

    Packet(byte[] data, long at) {
      this.data = data;
      this.at = at;
    }
  }

  // One socket reader feeds all tracks and RTSP control messages. Never wait for capacity.
  static final class Queue {
    static final int MAX_BYTES = 4 * 1024 * 1024;
    static final int MAX_PACKETS = 4096;
    static final long MAX_NS = TimeUnit.SECONDS.toNanos(3);
    private final ArrayDeque<Packet> packets = new ArrayDeque<>();
    private int bytes;
    private boolean overflow;
    private boolean closed;

    synchronized void offer(byte[] data, long now) {
      if (closed || overflow || data.length == 0) return;
      if (data.length > MAX_BYTES - bytes || packets.size() >= MAX_PACKETS || expired(now)) {
        // Dropping a random slice and continuing would corrupt reference pictures. End the
        // entire attempt through the normal Loader error path; the player owns reconnection.
        overflow = true;
        clear();
        return;
      }
      packets.addLast(new Packet(data, now));
      bytes += data.length;
      notifyAll();
    }

    synchronized int read(byte[] dst, int offset, int length, long timeoutMs)
        throws IOException, InterruptedException {
      if (length == 0) return 0;
      long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
      while (!closed && !overflow && packets.isEmpty()) {
        long left = end - System.nanoTime();
        if (left <= 0) return -1;
        TimeUnit.NANOSECONDS.timedWait(this, left);
      }
      if (closed) return -1;
      if (overflow || expired(System.nanoTime())) {
        overflow = true;
        clear();
        throw new IOException("RTP TCP backlog exceeded");
      }
      Packet p = packets.getFirst();
      int n = Math.min(length, p.data.length - p.offset);
      System.arraycopy(p.data, p.offset, dst, offset, n);
      p.offset += n;
      bytes -= n;
      if (p.offset == p.data.length) packets.removeFirst();
      return n;
    }

    synchronized void addTo(Snapshot out, long now) {
      out.packets += packets.size();
      out.bytes += bytes;
      if (overflow) out.overflows++;
      if (!packets.isEmpty()) {
        out.ageMs = Math.max(out.ageMs, TimeUnit.NANOSECONDS.toMillis(now - packets.getFirst().at));
      }
    }

    private boolean expired(long now) {
      return !packets.isEmpty() && now - packets.getFirst().at > MAX_NS;
    }

    synchronized void close() {
      closed = true;
      clear();
    }

    private void clear() {
      bytes = 0;
      packets.clear();
      notifyAll();
    }
  }
}
