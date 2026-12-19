package org.schabi.newpipe.player.rvi;

/** One sentence-like piece of a subtitle track, with its Vietnamese translation once ready. */
public final class ViSegment {
    public final long startMs;
    public final long endMs;
    public final String source;
    public volatile String vi;

    public ViSegment(final long startMs, final long endMs, final String source) {
        this.startMs = startMs;
        this.endMs = endMs;
        this.source = ViText.clean(source);
    }
}
