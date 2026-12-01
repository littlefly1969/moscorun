namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureGroupStatistics(BloodPressurePhase Phase, int Count, int MovementExcluded,
    int IrregularHeartbeatFlags, double? MeanSystolic, double? MeanDiastolic, double? MeanPulse,
    double? SystolicSampleDeviation, double? DiastolicSampleDeviation, int? MinSystolic, int? MaxSystolic,
    int? MinDiastolic, int? MaxDiastolic);
