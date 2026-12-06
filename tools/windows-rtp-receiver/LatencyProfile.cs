internal enum WirelessLatencyProfile
{
    UltraLow,
    Balanced,
    Stable
}

internal readonly record struct LatencyProfileSettings(
    WirelessLatencyProfile Profile,
    string WireName,
    int VideoReorderHoldMs,
    int VideoMaxReorderPackets,
    int AudioQueueCapacity,
    int AudioReorderWindowMs,
    int AudioMaxBlockAgeMs)
{
    public static LatencyProfileSettings For(WirelessLatencyProfile profile) => profile switch
    {
        WirelessLatencyProfile.UltraLow => new(
            WirelessLatencyProfile.UltraLow, "ultra-low",
            VideoReorderHoldMs: 8, VideoMaxReorderPackets: 32,
            AudioQueueCapacity: 20, AudioReorderWindowMs: 30, AudioMaxBlockAgeMs: 150),
        WirelessLatencyProfile.Stable => new(
            WirelessLatencyProfile.Stable, "stable",
            VideoReorderHoldMs: 45, VideoMaxReorderPackets: 128,
            AudioQueueCapacity: 40, AudioReorderWindowMs: 100, AudioMaxBlockAgeMs: 350),
        _ => new(
            WirelessLatencyProfile.Balanced, "balanced",
            VideoReorderHoldMs: 22, VideoMaxReorderPackets: 64,
            AudioQueueCapacity: 30, AudioReorderWindowMs: 60, AudioMaxBlockAgeMs: 250)
    };

    public static bool TryParse(string? raw, out WirelessLatencyProfile profile)
    {
        switch (raw?.ToLowerInvariant())
        {
            case "ultra-low":
                profile = WirelessLatencyProfile.UltraLow;
                return true;
            case "balanced":
                profile = WirelessLatencyProfile.Balanced;
                return true;
            case "stable":
                profile = WirelessLatencyProfile.Stable;
                return true;
            default:
                profile = WirelessLatencyProfile.Balanced;
                return false;
        }
    }
}
