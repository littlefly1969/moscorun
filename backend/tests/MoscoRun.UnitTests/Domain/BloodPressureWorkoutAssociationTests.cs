using MoscoRun.Domain.Analysis;

namespace MoscoRun.UnitTests.Domain;

public sealed class BloodPressureWorkoutAssociationTests
{
    private static readonly DateTimeOffset Start = new(2026, 12, 1, 8, 0, 0, TimeSpan.Zero);

    [Theory]
    [InlineData(-121, BloodPressurePhase.General)]
    [InlineData(-120, BloodPressurePhase.Before)]
    [InlineData(0, BloodPressurePhase.During)]
    [InlineData(59, BloodPressurePhase.During)]
    [InlineData(60, BloodPressurePhase.ImmediateRecovery)]
    [InlineData(75, BloodPressurePhase.EarlyRecovery)]
    [InlineData(120, BloodPressurePhase.IntermediateRecovery)]
    [InlineData(240, BloodPressurePhase.LateRecovery)]
    [InlineData(420, BloodPressurePhase.LateRecovery)]
    [InlineData(421, BloodPressurePhase.General)]
    public void Classifies_boundaries(int minute, BloodPressurePhase phase)
    {
        var owner = Guid.NewGuid();
        var workout = new BloodPressureWorkoutWindow(Guid.NewGuid(), owner, Start, Start.AddHours(1));
        var result = BloodPressureWorkoutAssociation.Classify(owner, Start.AddMinutes(minute), [workout]);
        result.Phase.Should().Be(phase);
    }

    [Fact]
    public void Recomputes_late_imports_and_never_uses_another_owner()
    {
        var owner = Guid.NewGuid();
        var other = new BloodPressureWorkoutWindow(Guid.NewGuid(), Guid.NewGuid(), Start, Start.AddHours(1));
        var own = other with { Id = Guid.NewGuid(), OwnerId = owner };
        BloodPressureWorkoutAssociation.Classify(owner, Start.AddHours(1), [other])
            .Phase.Should().Be(BloodPressurePhase.General);
        var result = BloodPressureWorkoutAssociation.Classify(owner, Start.AddHours(1), [other, own]);
        result.Candidates.Should().ContainSingle().Which.WorkoutId.Should().Be(own.Id);
    }

    [Fact]
    public void Keeps_ambiguous_candidates_without_selecting_one()
    {
        var owner = Guid.NewGuid();
        var first = new BloodPressureWorkoutWindow(Guid.NewGuid(), owner, Start, Start.AddHours(1));
        var second = new BloodPressureWorkoutWindow(Guid.NewGuid(), owner, Start.AddHours(2), Start.AddHours(3));
        var result = BloodPressureWorkoutAssociation.Classify(owner, Start.AddMinutes(90), [first, second]);
        result.Phase.Should().Be(BloodPressurePhase.Ambiguous);
        result.Candidates.Should().HaveCount(2);
    }
}
