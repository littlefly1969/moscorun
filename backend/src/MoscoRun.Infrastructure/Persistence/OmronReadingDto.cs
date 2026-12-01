using MoscoRun.Domain.Analysis;

namespace MoscoRun.Infrastructure.Persistence;

public sealed record OmronReadingDto(Guid Id, Guid AssignmentId, int UserSlot, DateTimeOffset MeasuredAt,
    int OffsetMinutes, DateTimeOffset ReceivedAt, int Systolic, int Diastolic, int Pulse, bool Movement,
    bool IrregularHeartbeat, bool ManuallyConfirmed, DateTimeOffset? ExcludedAt, BloodPressureContext Context)
{
    public int PulsePressure => Systolic - Diastolic;

    public double EstimatedMeanPressure => (Systolic + 2.0 * Diastolic) / 3.0;
}
