namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureReport(DateTimeOffset AsOf, DateTimeOffset From, DateTimeOffset To,
    int Readings, int Ambiguous, int MovementExcluded, IReadOnlyList<BloodPressureGroupStatistics> Groups,
    IReadOnlyList<BloodPressureRecoveryPair> RecoveryPairs, string Protocol);
