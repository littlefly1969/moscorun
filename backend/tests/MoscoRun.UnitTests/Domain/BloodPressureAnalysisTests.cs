using MoscoRun.Domain.Analysis;

namespace MoscoRun.UnitTests.Domain;

public sealed class BloodPressureAnalysisTests
{
    [Fact]
    public void Separates_general_and_recovery_and_never_pairs_ambiguous_or_movement_samples()
    {
        var owner = Guid.NewGuid();
        var start = new DateTimeOffset(2026, 12, 1, 10, 0, 0, TimeSpan.Zero);
        var workout = new BloodPressureWorkoutWindow(Guid.NewGuid(), owner, start, start.AddHours(1));
        var ambiguous = new BloodPressureWorkoutWindow(Guid.NewGuid(), owner, start.AddHours(2), start.AddHours(3));

        BloodPressureSample Sample(int minutes, int systolic, bool movement, params BloodPressureWorkoutWindow[] windows)
        {
            var at = start.AddMinutes(minutes);
            return new BloodPressureSample(Guid.NewGuid(), at, systolic, 80, 72, movement, false,
                BloodPressureWorkoutAssociation.Classify(owner, at, windows));
        }

        var data = new[]
        {
            Sample(-180, 120, false, workout),
            Sample(-170, 124, false, workout),
            Sample(-20, 130, false, workout),
            Sample(-10, 150, true, workout),
            Sample(65, 140, false, workout),
            Sample(90, 110, false, workout),
            Sample(95, 160, false, workout, ambiguous),
            Sample(100, 170, true, workout),
        };
        var report = BloodPressureAnalysis.Analyze(start.AddHours(8), start.AddHours(-4), start.AddHours(8), data);
        report.Readings.Should().Be(8);
        report.Ambiguous.Should().Be(1);
        report.MovementExcluded.Should().Be(2);
        var general = report.Groups.Single(x => x.Phase == BloodPressurePhase.General);
        general.MeanSystolic.Should().Be(122);
        general.SystolicSampleDeviation.Should().BeApproximately(Math.Sqrt(8), 0.00001);
        report.RecoveryPairs.Should().HaveCount(2);
        report.RecoveryPairs.Single(x => x.Phase == BloodPressurePhase.EarlyRecovery).DeltaSystolic.Should().Be(-20);
    }
}
