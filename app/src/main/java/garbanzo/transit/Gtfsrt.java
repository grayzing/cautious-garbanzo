package garbanzo.transit;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal GTFS-Realtime decoder: just the TripUpdate fields this app uses, read straight from the
 * protobuf wire format so no protobuf library is needed.
 */
final class Gtfsrt {
    static final class StopUpdate {
        int seq = -1;
        String stopId = "";
        long arrival, departure; // epoch seconds, 0 if absent
        boolean skipped;

        long time() {
            return departure > 0 ? departure : arrival;
        }
    }

    static final class TripUpdate {
        String tripId = "", routeId = "", startDate = "", vehicle = "";
        boolean canceled;
        final List<StopUpdate> stops = new ArrayList<>();
    }

    private final byte[] b;
    private int pos;

    private Gtfsrt(byte[] b) {
        this.b = b;
    }

    /** FeedMessage → trip updates (vehicle positions and alerts are ignored). */
    static List<TripUpdate> parse(byte[] data) {
        Gtfsrt r = new Gtfsrt(data);
        List<TripUpdate> out = new ArrayList<>();
        r.message(data.length, (field, wire, end) -> {
            if (field == 2 && wire == 2) { // entity
                r.message(end, (f2, w2, e2) -> {
                    if (f2 == 3 && w2 == 2) out.add(r.tripUpdate(e2)); // trip_update
                    else r.skip(w2);
                });
            } else {
                r.skip(wire);
            }
        });
        return out;
    }

    private interface Field {
        /** {@code end} is the end offset of a length-delimited field (only meaningful when wire == 2). */
        void read(int field, int wire, int end);
    }

    /** Iterates fields until {@code end}; length-delimited fields are positioned at their content. */
    private void message(int end, Field f) {
        while (pos < end) {
            long tag = varint();
            int field = (int) (tag >>> 3), wire = (int) (tag & 7);
            if (wire == 2) {
                int len = (int) varint();
                int stop = pos + len;
                f.read(field, wire, stop);
                pos = stop;
            } else {
                f.read(field, wire, -1);
            }
        }
    }

    private TripUpdate tripUpdate(int end) {
        TripUpdate tu = new TripUpdate();
        message(end, (field, wire, e) -> {
            if (field == 1 && wire == 2) { // trip (TripDescriptor)
                message(e, (f, w, e2) -> {
                    if (f == 1 && w == 2) tu.tripId = string(e2);
                    else if (f == 3 && w == 2) tu.startDate = string(e2);
                    else if (f == 5 && w == 2) tu.routeId = string(e2);
                    else if (f == 4 && w == 0) tu.canceled = varint() == 3;
                    else skip(w);
                });
            } else if (field == 2 && wire == 2) { // stop_time_update
                StopUpdate s = new StopUpdate();
                message(e, (f, w, e2) -> {
                    if (f == 1 && w == 0) s.seq = (int) varint();
                    else if (f == 2 && w == 2) s.arrival = eventTime(e2);
                    else if (f == 3 && w == 2) s.departure = eventTime(e2);
                    else if (f == 4 && w == 2) s.stopId = string(e2);
                    else if (f == 5 && w == 0) s.skipped = varint() == 1;
                    else skip(w);
                });
                tu.stops.add(s);
            } else if (field == 3 && wire == 2) { // vehicle
                message(e, (f, w, e2) -> {
                    if (f == 1 && w == 2) tu.vehicle = string(e2);
                    else skip(w);
                });
            } else {
                skip(wire);
            }
        });
        return tu;
    }

    private long eventTime(int end) {
        long[] t = {0};
        message(end, (f, w, e) -> {
            if (f == 2 && w == 0) t[0] = varint();
            else skip(w);
        });
        return t[0];
    }

    private String string(int end) {
        String s = new String(b, pos, end - pos, StandardCharsets.UTF_8);
        pos = end;
        return s;
    }

    private long varint() {
        long v = 0;
        int shift = 0;
        while (true) {
            byte x = b[pos++];
            v |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return v;
            shift += 7;
        }
    }

    /** Skips a non-length-delimited value (length-delimited ones are skipped by {@link #message}). */
    private void skip(int wire) {
        switch (wire) {
            case 0: varint(); break;
            case 1: pos += 8; break;
            case 5: pos += 4; break;
            case 2: break; // handled by caller via pos = stop
            default: throw new IllegalStateException("Unsupported wire type " + wire);
        }
    }
}
