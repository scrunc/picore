package org.illustro.picore.pack;

/** Where one player stands with one {@link PiPacks} pack. */
public enum PackStatus {
    /** Never sent to this player (this session). */
    NONE,
    /** Sent; the client has not finished downloading + applying it yet. */
    PENDING,
    /** The client applied it - its models / textures are on screen now. */
    LOADED,
    /** The player clicked "No" on the prompt (or has server packs disabled for this server). */
    DECLINED,
    /** Download failed, bad URL, or the client could not reload with it. */
    FAILED,
    /** No answer from the client within {@code packs.timeout-seconds}. */
    TIMEOUT,
    /** The client cannot take an extra pack: Bedrock (Geyser/Floodgate) or a Java client older than 1.20.3. */
    UNSUPPORTED;

    /** True for the states that will not change any more without a new {@link PiPacks#load} call. */
    public boolean isFinal() { return this != PENDING; }

    public boolean ok() { return this == LOADED; }
}
