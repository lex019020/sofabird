using System.Net.WebSockets;
using System.Text.Json;
using System.Threading.Channels;
using Microsoft.Extensions.Logging;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace Sofabird.Companion.Services;

/// <summary>
/// "Phone headphones": the sound VLC renders is captured (Windows process loopback, nothing else of the PC) and sent to
/// the phone as 48 kHz 16-bit stereo PCM over the encrypted WebSocket <c>/audio</c>. While a phone listens, the output
/// device VLC plays on (the TV) is muted — the device's own mute, applied after the capture point, so the phone still gets
/// the full sound (muting VLC's session in the mixer would not do: VLC follows it and goes silent itself). The phone
/// delays the picture (VLC's audio delay) by the latency it measures. When the last phone leaves or VLC is closed, the
/// device's mute is put back as it was; the mute is also written down, so that after a crash the next start puts it back.
/// </summary>
public sealed class PhoneAudioService
{
    /// <summary>The stream format: 48 kHz, 16-bit, stereo, little-endian PCM (4 bytes per frame).</summary>
    public static readonly WaveFormat Format = new(48000, 16, 2);

    private static readonly TimeSpan Tick = TimeSpan.FromMilliseconds(500);

    private readonly Func<int?> _vlcPid;
    private readonly string _muteFile;
    private readonly ILogger _log;
    private readonly object _gate = new();
    private int _listeners;
    private string? _mutedDevice;
    private bool _mutedBefore;

    /// <param name="vlcPid">The running VLC's process id, or <c>null</c>.</param>
    /// <param name="muteFile">Where the mute of the TV is written down while it lasts.</param>
    public PhoneAudioService(Func<int?> vlcPid, string muteFile, ILogger<PhoneAudioService> log)
    {
        _vlcPid = vlcPid;
        _muteFile = muteFile;
        _log = log;
    }

    /// <summary>
    /// At start: a mute of the TV still written down was left by a companion that did not stop properly — put it back.
    /// </summary>
    public void RestoreAfterCrash()
    {
        if (MuteRecord.Load(_muteFile) is not { } record) return;
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            using var device = enumerator.GetDevice(record.Device);
            if (!record.WasMuted) device.AudioEndpointVolume.Mute = false;
            _log.LogInformation("Phone audio: {Device} unmuted after an unclean stop", device.FriendlyName);
        }
        catch (Exception ex)
        {
            _log.LogWarning(ex, "Phone audio: the TV's mute could not be restored after an unclean stop");
        }
        MuteRecord.Delete(_muteFile);
    }

    /// <summary>Streams VLC's sound to <paramref name="ws"/> until the phone closes it or <paramref name="ct"/> fires.</summary>
    public async Task RunAsync(WebSocket ws, string desc, CancellationToken ct)
    {
        lock (_gate) _listeners++;
        _log.LogInformation("Phone audio: {Desc} listens", desc);
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var reader = Task.Run(() => DrainAsync(ws, cts), CancellationToken.None);
        var packets = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(64)
        {
            FullMode = BoundedChannelFullMode.DropOldest,
            SingleReader = true,
        });
        var sender = Task.Run(() => SendAsync(ws, packets.Reader, cts.Token), CancellationToken.None);
        WasapiRecorder? recorder = null;
        int? capturedPid = null;
        var peak = 0;
        var lastReport = DateTime.UtcNow;
        try
        {
            while (!cts.IsCancellationRequested && ws.State == WebSocketState.Open)
            {
                var pid = _vlcPid();
                if (pid != capturedPid)
                {
                    if (recorder is not null) await recorder.DisposeAsync().ConfigureAwait(false);
                    recorder = null;
                    capturedPid = pid;
                    if (pid is { } p)
                    {
                        recorder = await StartCaptureAsync(p, packets.Writer, v => { if (v > peak) peak = v; }).ConfigureAwait(false);
                        _log.LogInformation("Phone audio: capturing VLC {Pid}", p);
                    }
                }
                if (pid is { } current) MuteTv(current);
                else if (IsTvMuted) RestoreTv(); // VLC closed: the TV may be used for something else
                if (DateTime.UtcNow - lastReport > TimeSpan.FromSeconds(10))
                {
                    _log.LogInformation("Phone audio: {Desc}, VLC {Pid}, peak {Peak}", desc, pid, peak);
                    peak = 0;
                    lastReport = DateTime.UtcNow;
                }
                try { await Task.Delay(Tick, cts.Token).ConfigureAwait(false); }
                catch (OperationCanceledException) { break; }
            }
        }
        catch (Exception ex)
        {
            _log.LogWarning(ex, "Phone audio: {Desc} failed", desc);
        }
        finally
        {
            await cts.CancelAsync().ConfigureAwait(false);
            if (recorder is not null) await recorder.DisposeAsync().ConfigureAwait(false);
            packets.Writer.TryComplete();
            await Task.WhenAll(sender, reader).ConfigureAwait(false);
            if (ws.State is WebSocketState.Open or WebSocketState.CloseReceived)
            {
                try
                {
                    using var close = new CancellationTokenSource(TimeSpan.FromSeconds(1));
                    await ws.CloseOutputAsync(WebSocketCloseStatus.NormalClosure, null, close.Token).ConfigureAwait(false);
                }
                catch (Exception e) when (e is WebSocketException or OperationCanceledException) { }
            }
            bool last;
            lock (_gate) last = --_listeners == 0;
            if (last) RestoreTv();
            _log.LogInformation("Phone audio: {Desc} left", desc);
        }
    }

    private async Task<WasapiRecorder> StartCaptureAsync(int pid, ChannelWriter<byte[]> packets, Action<int> peak)
    {
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 19041))
            throw new PlatformNotSupportedException("Capturing one app's sound needs Windows 10 2004 or later");
        var recorder = await new WasapiRecorderBuilder()
            .WithProcessLoopback((uint)pid, ProcessLoopbackMode.IncludeTargetProcessTree)
            .WithFormat(Format)
            .WithBufferLength(20)
            .BuildAsync().ConfigureAwait(false);
        recorder.DataAvailable += (buffer, _, _, _) =>
        {
            if (buffer.IsEmpty) return;
            var max = 0;
            for (var i = 0; i + 1 < buffer.Length; i += 64)
            {
                var s = Math.Abs((int)(short)(buffer[i] | buffer[i + 1] << 8));
                if (s > max) max = s;
            }
            peak(max);
            packets.TryWrite(buffer.ToArray());
        };
        recorder.RecordingStopped += (_, e) =>
        {
            if (e.Exception is not null) _log.LogWarning(e.Exception, "Phone audio: the capture of VLC {Pid} stopped", pid);
        };
        recorder.StartRecording();
        return recorder;
    }

    private static async Task SendAsync(WebSocket ws, ChannelReader<byte[]> packets, CancellationToken ct)
    {
        try
        {
            await foreach (var packet in packets.ReadAllAsync(ct).ConfigureAwait(false))
                await ws.SendAsync(packet, WebSocketMessageType.Binary, true, ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException) { }
        catch (WebSocketException) { }
    }

    /// <summary>Reads (and ignores) what the phone sends, so a close from it is noticed.</summary>
    private static async Task DrainAsync(WebSocket ws, CancellationTokenSource cts)
    {
        var buffer = new byte[1024];
        try
        {
            while (ws.State == WebSocketState.Open)
            {
                var r = await ws.ReceiveAsync(buffer, cts.Token).ConfigureAwait(false);
                if (r.MessageType == WebSocketMessageType.Close) break;
            }
        }
        catch (OperationCanceledException) { }
        catch (WebSocketException) { }
        finally
        {
            await cts.CancelAsync().ConfigureAwait(false);
        }
    }

    /// <summary>Mutes the device VLC plays on (once per device; a manual unmute meanwhile is left alone).</summary>
    private void MuteTv(int pid)
    {
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            var device = VlcDevice(enumerator, pid);
            if (device is null) return;
            using (device)
            {
                lock (_gate)
                {
                    if (_listeners == 0 || device.ID == _mutedDevice) return;
                    RestoreTvLocked(enumerator);
                    _mutedBefore = device.AudioEndpointVolume.Mute;
                    MuteRecord.Save(_muteFile, new MuteRecord(device.ID, _mutedBefore));
                    device.AudioEndpointVolume.Mute = true;
                    _mutedDevice = device.ID;
                }
                _log.LogInformation("Phone audio: {Device} muted (was muted: {Before})", device.FriendlyName, _mutedBefore);
            }
        }
        catch (Exception ex)
        {
            _log.LogWarning(ex, "Phone audio: the TV could not be muted");
        }
    }

    private bool IsTvMuted
    {
        get { lock (_gate) return _mutedDevice is not null; }
    }

    private void RestoreTv()
    {
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            lock (_gate) RestoreTvLocked(enumerator);
        }
        catch (Exception ex)
        {
            _log.LogWarning(ex, "Phone audio: the TV's mute could not be restored");
        }
    }

    private void RestoreTvLocked(MMDeviceEnumerator enumerator)
    {
        if (_mutedDevice is not { } id) return;
        _mutedDevice = null;
        using var device = enumerator.GetDevice(id);
        if (!_mutedBefore) device.AudioEndpointVolume.Mute = false;
        MuteRecord.Delete(_muteFile);
        _log.LogInformation("Phone audio: {Device} unmuted", device.FriendlyName);
    }

    /// <summary>The output device with VLC's active session (where its sound goes now), or <c>null</c>.</summary>
    private static MMDevice? VlcDevice(MMDeviceEnumerator enumerator, int pid)
    {
        MMDevice? found = null;
        foreach (var device in enumerator.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
        {
            if (found is null)
            {
                var sessions = device.AudioSessionManager;
                sessions.RefreshSessions();
                var list = sessions.Sessions;
                for (var i = 0; i < list.Count; i++)
                {
                    var s = list[i];
                    if (s.GetProcessID == (uint)pid && s.State == NAudio.CoreAudioApi.Interfaces.AudioSessionState.AudioSessionStateActive)
                    {
                        found = device;
                        break;
                    }
                }
            }
            if (!ReferenceEquals(found, device)) device.Dispose();
        }
        return found;
    }
}

/// <summary>The TV's mute while the phone plays the sound: which device, and whether it was muted before.</summary>
internal sealed record MuteRecord(string Device, bool WasMuted)
{
    public static MuteRecord? Load(string path)
    {
        try
        {
            if (!File.Exists(path)) return null;
            var record = JsonSerializer.Deserialize<MuteRecord>(File.ReadAllText(path));
            return string.IsNullOrEmpty(record?.Device) ? null : record;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException)
        {
            return null;
        }
    }

    public static void Save(string path, MuteRecord record)
    {
        try { File.WriteAllText(path, JsonSerializer.Serialize(record)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    public static void Delete(string path)
    {
        try { File.Delete(path); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
}
