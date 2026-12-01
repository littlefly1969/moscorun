namespace MoscoRun.Infrastructure.Persistence;

internal sealed class OmronProfileRow
{
    public Guid Id { get; init; }

    public Guid OwnerId { get; init; }

    public Guid DeviceId { get; init; }

    public string CuffKey { get; init; } = string.Empty;

    public int UserSlot { get; init; }

    public DateTimeOffset ConfirmedAt { get; init; }

    public bool ExclusiveUse { get; init; }

    public DateTimeOffset? RevokedAt { get; set; }
}
