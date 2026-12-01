namespace MoscoRun.Domain.Analysis;

/// <summary>One attributed cuff measurement, not continuous arterial monitoring.</summary>
public sealed record BloodPressureSample(Guid Id, DateTimeOffset Time, int Systolic, int Diastolic, int Pulse,
    bool Movement, bool IrregularHeartbeat, BloodPressureContext Context);
