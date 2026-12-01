using MoscoRun.Domain.Measurements;

namespace MoscoRun.UnitTests.Domain;

public sealed class OmronNativeRecordTests
{
    [Fact]
    public void Decodes_same_fixture_as_android_without_inventing_timestamp()
    {
        const string fixture = "50631a48f02803de000000000000";
        var first = OmronNativeRecord.Decode(fixture, 17);
        first.LocalTime.Should().Be(new DateTime(2026, 12, 1, 8, 15, 30, DateTimeKind.Unspecified));
        first.Systolic.Should().Be(124);
        first.Diastolic.Should().Be(80);
        first.Pulse.Should().Be(72);
        first.Movement.Should().BeTrue();
        first.IrregularHeartbeat.Should().BeTrue();
        OmronNativeRecord.Decode(fixture.ToUpperInvariant(), 17).Should().Be(first);
        OmronNativeRecord.Decode(fixture, 18).RecordKey.Should().NotBe(first.RecordKey);
    }

    [Theory]
    [InlineData("ffffffffffffffffffffffffffff", 0)]
    [InlineData("50631a48f02803ff000000000000", 0)]
    [InlineData("bad", 0)]
    [InlineData("50631a48f02803de000000000000", 100)]
    public void Rejects_invalid_native_records(string hex, int slot)
    {
        Action act = () => OmronNativeRecord.Decode(hex, slot);
        act.Should().Throw<ArgumentException>();
    }
}
