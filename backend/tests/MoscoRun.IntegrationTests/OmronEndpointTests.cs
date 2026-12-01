using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using MoscoRun.Domain.Devices;
using MoscoRun.Infrastructure.Persistence;

namespace MoscoRun.IntegrationTests;

public sealed class OmronEndpointTests(ApiFactory factory)
{
    private const string Profiles = "/api/v1/omron/profiles";
    private const string Readings = "/api/v1/omron/readings";
    private static CancellationToken Ct => TestContext.Current.CancellationToken;

    private static string NewCuff() => Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(32));

    private static string Native(DateTime t)
    {
        var bytes = new byte[14];
        bytes[0] = 80;
        bytes[1] = 99;
        bytes[2] = (byte)(t.Year - 2000);
        bytes[3] = 72;
        bytes[4] = (byte)((t.Month << 2) | (t.Day >> 3));
        bytes[5] = (byte)(((t.Day & 7) << 5) | t.Hour);
        bytes[6] = (byte)(t.Minute >> 2);
        bytes[7] = (byte)(((t.Minute & 3) << 6) | t.Second);
        return Convert.ToHexStringLower(bytes);
    }

    [Fact]
    public async Task Shared_cuff_isolation_confirmation_idempotency_revocation_and_exclusion()
    {
        var (user, _) = await factory.CreateUserClientAsync();
        var (otherUser, _) = await factory.CreateUserClientAsync();
        var (phone, _) = await factory.CreateDeviceClientAsync(user, "Phone", DeviceKind.PhoneBridge);
        var (otherPhone, _) = await factory.CreateDeviceClientAsync(otherUser, "Other", DeviceKind.PhoneBridge);
        var cuff = NewCuff();
        var bind = new OmronProfileRequest(Guid.NewGuid(), cuff, 1, true);
        (await phone.PostAsJsonAsync(Profiles, bind, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        (await otherPhone.PostAsJsonAsync(Profiles, bind with { AssignmentId = Guid.NewGuid() }, Ct))
            .StatusCode.Should().Be(HttpStatusCode.Conflict);
        var second = bind with { AssignmentId = Guid.NewGuid(), UserSlot = 2 };
        (await otherPhone.PostAsJsonAsync(Profiles, second, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);

        var measured = factory.Time.GetUtcNow().AddDays(-1);
        measured = new DateTimeOffset(measured.Year, measured.Month, measured.Day, measured.Hour, measured.Minute, measured.Second, TimeSpan.Zero);
        var historical = new OmronReadingRequest(bind.AssignmentId, 17, Native(measured.DateTime), measured, false);
        (await phone.PostAsJsonAsync(Readings, historical, Ct)).StatusCode.Should().Be(HttpStatusCode.Conflict);
        (await otherPhone.PostAsJsonAsync(Readings, historical with { ManuallyConfirmed = true }, Ct))
            .StatusCode.Should().Be(HttpStatusCode.Conflict);
        var approved = historical with { ManuallyConfirmed = true };
        var first = await phone.PostAsJsonAsync(Readings, approved, Ct);
        first.StatusCode.Should().Be(HttpStatusCode.OK);
        var row = (await first.Content.ReadFromJsonAsync<OmronReadingDto>(Json.Options, Ct))!;
        var replay = await phone.PostAsJsonAsync(Readings, approved, Ct);
        (await replay.Content.ReadFromJsonAsync<OmronReadingDto>(Json.Options, Ct))!.Id.Should().Be(row.Id);
        (await user.GetFromJsonAsync<OmronReadingPage>(Readings, Json.Options, Ct))!.Items.Should().ContainSingle();
        (await otherUser.GetFromJsonAsync<OmronReadingPage>(Readings, Json.Options, Ct))!.Items.Should().BeEmpty();

        (await otherUser.PostAsync(Readings + "/" + row.Id + "/exclude", null, Ct)).StatusCode.Should().Be(HttpStatusCode.NotFound);
        (await user.PostAsync(Readings + "/" + row.Id + "/exclude", null, Ct)).StatusCode.Should().Be(HttpStatusCode.NoContent);
        (await phone.PostAsJsonAsync(Readings, approved, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        (await user.GetFromJsonAsync<OmronReadingPage>(Readings, Json.Options, Ct))!.Items.Should().BeEmpty();

        (await user.PostAsync(Profiles + "/" + bind.AssignmentId + "/revoke", null, Ct)).StatusCode.Should().Be(HttpStatusCode.NoContent);
        (await phone.PostAsJsonAsync(Readings, approved, Ct)).StatusCode.Should().Be(HttpStatusCode.Conflict);
        var replacement = bind with { AssignmentId = Guid.NewGuid() };
        (await otherPhone.PostAsJsonAsync(Profiles, replacement, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        (await otherPhone.PostAsJsonAsync(Readings, approved with { AssignmentId = replacement.AssignmentId }, Ct))
            .StatusCode.Should().Be(HttpStatusCode.Conflict);
    }

    [Fact]
    public async Task Late_workout_import_reclassifies_pressure_and_exclusion_removes_it_from_analysis()
    {
        var (user, _) = await factory.CreateUserClientAsync();
        var (phone, _) = await factory.CreateDeviceClientAsync(user, "Phone", DeviceKind.PhoneBridge);
        var bind = new OmronProfileRequest(Guid.NewGuid(), NewCuff(), 1, false);
        (await phone.PostAsJsonAsync(Profiles, bind, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        var now = factory.Time.GetUtcNow().AddHours(-4);
        var start = new DateTimeOffset(now.Year, now.Month, now.Day, now.Hour, now.Minute, now.Second, TimeSpan.Zero);
        var before = start.AddMinutes(-10);
        var after = start.AddMinutes(45);
        var first = new OmronReadingRequest(bind.AssignmentId, 1, Native(before.DateTime), before, true);
        var second = new OmronReadingRequest(bind.AssignmentId, 2, Native(after.DateTime), after, true);
        (await phone.PostAsJsonAsync(Readings, first, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        (await phone.PostAsJsonAsync(Readings, second, Ct)).StatusCode.Should().Be(HttpStatusCode.OK);
        (await user.GetFromJsonAsync<OmronReadingPage>(Readings, Json.Options, Ct))!.Items
            .Should().OnlyContain(x => x.Context.Phase == MoscoRun.Domain.Analysis.BloodPressurePhase.General);

        using var workout = await phone.PostAsJsonAsync("/api/v1/ingest/workouts", new
        {
            source = "samsung-health",
            sourceId = "omron-late-context",
            revision = 1,
            activityType = "RUNNING",
            startedAt = start,
            endedAt = start.AddMinutes(30),
            activeDurationSeconds = 1800,
            distanceM = 5000,
        }, Ct);
        workout.EnsureSuccessStatusCode();
        var id = (await workout.Content.ReadFromJsonAsync<MoscoRun.Api.Features.Workouts.WorkoutSummaryDto>(Ct))!.Id;
        var rows = (await user.GetFromJsonAsync<OmronReadingPage>(Readings + "?workoutId=" + id, Json.Options, Ct))!.Items;
        rows.Should().HaveCount(2);
        rows[0].Context.Phase.Should().Be(MoscoRun.Domain.Analysis.BloodPressurePhase.EarlyRecovery);
        rows[1].Context.Phase.Should().Be(MoscoRun.Domain.Analysis.BloodPressurePhase.Before);
        var analysis = "/api/v1/omron/analysis?workoutId=" + id;
        var report = (await user.GetFromJsonAsync<MoscoRun.Domain.Analysis.BloodPressureReport>(analysis, Json.Options, Ct))!;
        report.RecoveryPairs.Should().ContainSingle();
        (await user.PostAsync(Readings + "/" + rows[0].Id + "/exclude", null, Ct)).StatusCode.Should().Be(HttpStatusCode.NoContent);
        (await user.GetFromJsonAsync<MoscoRun.Domain.Analysis.BloodPressureReport>(analysis, Json.Options, Ct))!
            .RecoveryPairs.Should().BeEmpty();
    }

    [Fact]
    public async Task Scale_agent_cannot_bind_or_upload()
    {
        var (user, _) = await factory.CreateUserClientAsync();
        var (scale, _) = await factory.CreateDeviceClientAsync(user);
        var request = new OmronProfileRequest(Guid.NewGuid(), NewCuff(), 1, false);
        (await scale.PostAsJsonAsync(Profiles, request, Ct)).StatusCode.Should().Be(HttpStatusCode.Forbidden);
        (await scale.GetAsync(Readings, Ct)).StatusCode.Should().Be(HttpStatusCode.Forbidden);
    }
}
