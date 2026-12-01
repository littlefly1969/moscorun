namespace MoscoRun.Infrastructure.Persistence;

internal sealed class OmronReadingRow
{
    public Guid Id { get; init; }

    public Guid OwnerId { get; init; }

    public Guid BindingId { get; init; }

    public string CuffKey { get; init; } = string.Empty;

    public int UserSlot { get; init; }

    public string RecordKey { get; init; } = string.Empty;

    public string NativeHex { get; init; } = string.Empty;

    public int MemorySlot { get; init; }

    public DateTimeOffset MeasuredAt { get; init; }

    public int OffsetMinutes { get; init; }

    public DateTimeOffset ReceivedAt { get; init; }

    public int Systolic { get; init; }

    public int Diastolic { get; init; }

    public int Pulse { get; init; }

    public bool Movement { get; init; }

    public bool IrregularHeartbeat { get; init; }

    public bool ManuallyConfirmed { get; init; }

    public DateTimeOffset? ExcludedAt { get; set; }
}
