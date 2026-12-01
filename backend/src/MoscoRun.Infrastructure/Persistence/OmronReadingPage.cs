namespace MoscoRun.Infrastructure.Persistence;

public sealed record OmronReadingPage(DateTimeOffset AsOf, IReadOnlyList<OmronReadingDto> Items, bool HasMore);
