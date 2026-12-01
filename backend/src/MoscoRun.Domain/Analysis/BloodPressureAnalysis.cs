namespace MoscoRun.Domain.Analysis;

/// <summary>Descriptive analysis. General does not mean standardized resting pressure; no clinical diagnoses or causal estimates.</summary>
public static class BloodPressureAnalysis
{
    public const string Protocol = "omron-context-descriptive-v1";

    public static BloodPressureReport Analyze(DateTimeOffset asOf, DateTimeOffset from, DateTimeOffset to,
        IEnumerable<BloodPressureSample> readings)
    {
        var samples = readings.Where(x => x.Time >= from && x.Time <= to && x.Time <= asOf).ToArray();
        var groups = samples.GroupBy(x => x.Context.Phase).OrderBy(g => g.Key)
            .Select(g => Statistics(g.Key, g.ToArray())).ToArray();
        var paired = samples.Where(x => !x.Movement && x.Context.Phase != BloodPressurePhase.Ambiguous &&
                x.Context.Candidates.Count == 1)
            .GroupBy(x => x.Context.Candidates[0].WorkoutId).SelectMany(g => RecoveryPairs(g.Key, g.ToArray()))
            .OrderBy(x => x.WorkoutId).ThenBy(x => x.Phase).ToArray();
        return new BloodPressureReport(asOf, from, to, samples.Length,
            samples.Count(x => x.Context.Phase == BloodPressurePhase.Ambiguous), samples.Count(x => x.Movement),
            groups, paired, Protocol);
    }

    private static BloodPressureGroupStatistics Statistics(BloodPressurePhase phase, BloodPressureSample[] samples)
    {
        var valid = samples.Where(x => !x.Movement).ToArray();
        if (valid.Length == 0)
        {
            return new BloodPressureGroupStatistics(phase, 0, samples.Length, samples.Count(x => x.IrregularHeartbeat),
                null, null, null, null, null, null, null, null, null);
        }

        return new BloodPressureGroupStatistics(phase, valid.Length, samples.Length - valid.Length,
            samples.Count(x => x.IrregularHeartbeat), valid.Average(x => x.Systolic), valid.Average(x => x.Diastolic),
            valid.Average(x => x.Pulse), Deviation(valid.Select(x => x.Systolic).ToArray()),
            Deviation(valid.Select(x => x.Diastolic).ToArray()), valid.Min(x => x.Systolic), valid.Max(x => x.Systolic),
            valid.Min(x => x.Diastolic), valid.Max(x => x.Diastolic));
    }

    private static double? Deviation(int[] values)
    {
        if (values.Length < 2)
        {
            return null;
        }

        var average = values.Average();
        return Math.Sqrt(values.Sum(x => (x - average) * (x - average)) / (values.Length - 1));
    }

    private static IEnumerable<BloodPressureRecoveryPair> RecoveryPairs(Guid workoutId, BloodPressureSample[] samples)
    {
        var before = samples.Where(x => x.Context.Phase == BloodPressurePhase.Before)
            .OrderByDescending(x => x.Time).ThenBy(x => x.Id).FirstOrDefault();
        if (before is null)
        {
            yield break;
        }

        var phases = samples.Where(x => x.Context.Phase is BloodPressurePhase.ImmediateRecovery or
            BloodPressurePhase.EarlyRecovery or BloodPressurePhase.IntermediateRecovery or BloodPressurePhase.LateRecovery)
            .GroupBy(x => x.Context.Phase);
        foreach (var phase in phases)
        {
            var after = phase.OrderBy(x => x.Time).ThenBy(x => x.Id).First();
            yield return new BloodPressureRecoveryPair(workoutId, before.Id, after.Id, phase.Key,
                -before.Context.Candidates[0].Offset.TotalMinutes, after.Context.Candidates[0].Offset.TotalMinutes,
                after.Systolic - before.Systolic, after.Diastolic - before.Diastolic, after.Pulse - before.Pulse);
        }
    }
}
