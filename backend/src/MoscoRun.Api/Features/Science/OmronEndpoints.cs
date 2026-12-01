using System.Security.Claims;
using Microsoft.AspNetCore.Http.HttpResults;
using MoscoRun.Api.Auth;
using MoscoRun.Domain.Analysis;
using MoscoRun.Infrastructure.Persistence;

namespace MoscoRun.Api.Features.Science;

internal static class OmronEndpoints
{
    public static RouteGroupBuilder MapOmronEndpoints(this RouteGroupBuilder v1)
    {
        var group = v1.MapGroup("/omron").WithTags("Pressione arteriosa OMRON");
        group.MapPost("/profiles", BindAsync).RequireAuthorization(Policies.ScientificIngest)
            .WithName("BindOmronProfile");
        group.MapGet("/profiles", ProfilesAsync).RequireAuthorization(Policies.WorkoutReader)
            .WithName("ListOmronProfiles");
        group.MapPost("/profiles/{id:guid}/revoke", RevokeAsync).RequireAuthorization(Policies.WorkoutReader)
            .WithName("RevokeOmronProfile");
        group.MapPost("/readings", IngestAsync).RequireAuthorization(Policies.ScientificIngest)
            .WithName("IngestOmronReading");
        group.MapGet("/readings", ReadAsync).RequireAuthorization(Policies.WorkoutReader)
            .WithName("ListOmronReadings");
        group.MapGet("/analysis", AnalysisAsync).RequireAuthorization(Policies.WorkoutReader)
            .WithName("GetOmronAnalysis");
        group.MapPost("/readings/{id:guid}/exclude", ExcludeAsync).RequireAuthorization(Policies.User)
            .WithName("ExcludeOmronReading");
        return v1;
    }

    private static async Task<Results<Ok<OmronProfileDto>, ValidationProblem, ProblemHttpResult>> BindAsync(
        OmronProfileRequest request, ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock,
        HttpContext http, CancellationToken ct)
    {
        NoStore(http);
        try
        {
            return TypedResults.Ok(await new OmronReadingStore(db, clock).BindAsync(principal.OwnerId(), principal.DeviceId(), request, ct));
        }
        catch (ArgumentException)
        {
            return Invalid();
        }
        catch (InvalidOperationException)
        {
            return Conflict();
        }
    }

    private static async Task<Ok<IReadOnlyList<OmronProfileDto>>> ProfilesAsync(
        ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock, HttpContext http, CancellationToken ct)
    {
        NoStore(http);
        return TypedResults.Ok(await new OmronReadingStore(db, clock).ProfilesAsync(principal.OwnerId(), Device(principal), ct));
    }

    private static async Task<Results<NoContent, NotFound, ProblemHttpResult>> RevokeAsync(
        Guid id, ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock, HttpContext http, CancellationToken ct)
    {
        NoStore(http);
        try
        {
            return await new OmronReadingStore(db, clock).RevokeAsync(principal.OwnerId(), Device(principal), id, ct)
                ? TypedResults.NoContent()
                : TypedResults.NotFound();
        }
        catch (InvalidOperationException)
        {
            return Conflict();
        }
    }

    private static async Task<Results<Ok<OmronReadingDto>, ValidationProblem, ProblemHttpResult>> IngestAsync(
        OmronReadingRequest request, ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock,
        HttpContext http, CancellationToken ct)
    {
        NoStore(http);
        try
        {
            return TypedResults.Ok(await new OmronReadingStore(db, clock).IngestAsync(principal.OwnerId(), principal.DeviceId(), request, ct));
        }
        catch (ArgumentException)
        {
            return Invalid();
        }
        catch (InvalidOperationException)
        {
            return Conflict();
        }
    }

    private static async Task<Results<Ok<OmronReadingPage>, ValidationProblem, NotFound>> ReadAsync(
        ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock, HttpContext http, CancellationToken ct,
        DateTimeOffset? asOf, DateTimeOffset? from, DateTimeOffset? to, Guid? workoutId, DateTimeOffset? beforeTime,
        Guid? beforeId, int? limit)
    {
        NoStore(http);
        var cutoff = asOf ?? clock.GetUtcNow();
        var end = to ?? cutoff;
        try
        {
            if (beforeTime.HasValue && !asOf.HasValue)
            {
                return Invalid();
            }

            return TypedResults.Ok(await new OmronReadingStore(db, clock).ReadAsync(principal.OwnerId(),
                cutoff, from ?? end.AddDays(-90), end, workoutId, beforeTime, beforeId, limit ?? 100, ct));
        }
        catch (ArgumentException)
        {
            return Invalid();
        }
        catch (KeyNotFoundException)
        {
            return TypedResults.NotFound();
        }
    }

    private static async Task<Results<Ok<BloodPressureReport>, ValidationProblem, NotFound>> AnalysisAsync(
        ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock, HttpContext http, CancellationToken ct,
        DateTimeOffset? asOf, DateTimeOffset? from, DateTimeOffset? to, Guid? workoutId)
    {
        NoStore(http);
        var cutoff = asOf ?? clock.GetUtcNow();
        var end = to ?? cutoff;
        try
        {
            return TypedResults.Ok(await new OmronAnalysisReader(db, clock).ReadAsync(principal.OwnerId(), cutoff,
                from ?? end.AddDays(-90), end, workoutId, ct));
        }
        catch (ArgumentException)
        {
            return Invalid();
        }
        catch (KeyNotFoundException)
        {
            return TypedResults.NotFound();
        }
    }

    private static async Task<Results<NoContent, NotFound, ProblemHttpResult>> ExcludeAsync(
        Guid id, ClaimsPrincipal principal, MoscoRunDbContext db, TimeProvider clock, HttpContext http, CancellationToken ct)
    {
        NoStore(http);
        try
        {
            return await new OmronReadingStore(db, clock).ExcludeAsync(principal.OwnerId(), id, ct)
                ? TypedResults.NoContent()
                : TypedResults.NotFound();
        }
        catch (InvalidOperationException)
        {
            return Conflict();
        }
    }

    private static Guid? Device(ClaimsPrincipal principal) =>
        principal.HasClaim(x => string.Equals(x.Type, MoscoRunClaims.DeviceId, StringComparison.Ordinal))
            ? principal.DeviceId()
            : null;

    private static void NoStore(HttpContext http) => http.Response.Headers.CacheControl = "private, no-store";

    private static ValidationProblem Invalid() => TypedResults.ValidationProblem(new Dictionary<string, string[]>(StringComparer.Ordinal)
    {
        ["omron"] = ["Profilo, misura, orologio o intervallo non validi."],
    });

    private static ProblemHttpResult Conflict() =>
        TypedResults.Problem("Assegnazione, conferma o record OMRON non disponibile.", statusCode: StatusCodes.Status409Conflict);
}
