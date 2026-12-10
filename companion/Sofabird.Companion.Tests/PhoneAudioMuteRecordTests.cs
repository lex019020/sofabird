using Sofabird.Companion.Services;
using Xunit;

namespace Sofabird.Companion.Tests;

/// <summary>The written-down mute of the TV ("Phone headphones"), which a start after a crash puts back.</summary>
public sealed class PhoneAudioMuteRecordTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("sofabird-mute-").FullName;

    private string File(string name = "phone-audio-mute.json") => Path.Combine(_dir, name);

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void A_saved_mute_is_read_back()
    {
        var record = new MuteRecord("{0.0.0.00000000}.{tv}", WasMuted: false);
        MuteRecord.Save(File(), record);

        Assert.Equal(record, MuteRecord.Load(File()));
    }

    [Fact]
    public void Nothing_is_read_after_a_delete_or_without_a_file()
    {
        MuteRecord.Save(File(), new MuteRecord("tv", WasMuted: true));
        MuteRecord.Delete(File());

        Assert.Null(MuteRecord.Load(File()));
        Assert.Null(MuteRecord.Load(File("missing.json")));
        MuteRecord.Delete(File("missing.json")); // no error
    }

    [Theory]
    [InlineData("")]
    [InlineData("not json")]
    [InlineData("{\"Device\":\"\",\"WasMuted\":false}")]
    [InlineData("null")]
    public void A_damaged_file_reads_as_nothing(string text)
    {
        System.IO.File.WriteAllText(File(), text);

        Assert.Null(MuteRecord.Load(File()));
    }
}
