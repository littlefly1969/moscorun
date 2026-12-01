import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { MemoryRouter } from "react-router";
import { http, HttpResponse } from "msw";
import { server } from "../../test/server";
import { OmronPressurePanel } from "./OmronPressurePanel";

const at = "2026-11-26T12:00:00Z";
const row = {
  id: "reading1",
  assignmentId: "profile1",
  userSlot: 1,
  measuredAt: at,
  receivedAt: at,
  offsetMinutes: 60,
  systolic: 120,
  diastolic: 80,
  pulse: 70,
  movement: false,
  irregularHeartbeat: false,
  manuallyConfirmed: true,
  excludedAt: null,
  context: { phase: "Before", candidates: [{ workoutId: "w1", phase: "Before", offset: "-00:10:00" }] },
  pulsePressure: 40,
  estimatedMeanPressure: 93.3,
};
const report = {
  asOf: at,
  from: at,
  to: at,
  readings: 1,
  ambiguous: 0,
  movementExcluded: 0,
  groups: [
    {
      phase: "Before",
      count: 1,
      movementExcluded: 0,
      irregularHeartbeatFlags: 0,
      meanSystolic: 120,
      meanDiastolic: 80,
      meanPulse: 70,
      systolicSampleDeviation: null,
      diastolicSampleDeviation: null,
      minSystolic: 120,
      maxSystolic: 120,
      minDiastolic: 80,
      maxDiastolic: 80,
    },
  ],
  recoveryPairs: [],
  protocol: "omron-context-descriptive-v1",
};

function mount(workoutId?: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <OmronPressurePanel workoutId={workoutId} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("pressione OMRON", () => {
  it("mostra profilo, paginazione, provenienza e analisi; esclude solo dopo conferma", async () => {
    let excluded = false;
    let revoked = false;
    server.use(
      http.get("*/api/v1/omron/profiles", () =>
        HttpResponse.json([
          {
            id: "profile1",
            deviceId: "phone1",
            cuffKey: "cuff",
            userSlot: 1,
            confirmedAt: at,
            exclusiveUse: false,
            revokedAt: revoked ? at : null,
          },
        ]),
      ),
      http.get("*/api/v1/omron/readings", ({ request }) => {
        const cursor = new URL(request.url).searchParams.get("beforeId");
        return HttpResponse.json({
          asOf: at,
          hasMore: !excluded && !cursor,
          items: excluded ? [] : cursor ? [{ ...row, id: "reading2", systolic: 122, movement: true }] : [row],
        });
      }),
      http.get("*/api/v1/omron/analysis", () => HttpResponse.json(report)),
      http.post("*/api/v1/omron/readings/reading1/exclude", () => {
        excluded = true;
        return new HttpResponse(null, { status: 204 });
      }),
      http.post("*/api/v1/omron/profiles/profile1/revoke", () => {
        revoked = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    mount();
    await userEvent.click(screen.getByRole("button", { name: "Apri pressione OMRON" }));
    expect(await screen.findByText("120/80")).toBeInTheDocument();
    expect(screen.getByText("Confermata individualmente")).toBeInTheDocument();
    expect(await screen.findByText(/Uso condiviso, conferma individuale/)).toBeInTheDocument();
    expect(await screen.findByText(/Nessuna coppia non ambigua/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Altre misure OMRON" }));
    expect(await screen.findByText("122/80")).toBeInTheDocument();
    const readings = screen.getByRole("region", { name: "Misure OMRON" });
    await userEvent.click(
      within(within(readings).getByRole("row", { name: /120\/80/ })).getByRole("button", { name: "Escludi misura" }),
    );
    await userEvent.click(screen.getByRole("button", { name: "Annulla" }));
    expect(excluded).toBe(false);
    await userEvent.click(
      within(within(readings).getByRole("row", { name: /120\/80/ })).getByRole("button", { name: "Escludi misura" }),
    );
    await userEvent.click(screen.getByRole("button", { name: "Conferma operazione" }));
    expect(await screen.findByText("Nessuna misura confermata.")).toBeInTheDocument();
    expect(excluded).toBe(true);
    await userEvent.click(screen.getByRole("button", { name: "Revoca profilo 1" }));
    await userEvent.click(screen.getByRole("button", { name: "Conferma operazione" }));
    expect(await screen.findByText(/Revocato/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Chiudi pressione OMRON" }));
  });

  it("filtra per seduta e distingue errore dall'assenza di dati", async () => {
    server.use(
      http.get("*/api/v1/omron/readings", ({ request }) => {
        expect(new URL(request.url).searchParams.get("workoutId")).toBe("w1");
        return new HttpResponse(null, { status: 503 });
      }),
      http.get("*/api/v1/omron/analysis", ({ request }) => {
        expect(new URL(request.url).searchParams.get("workoutId")).toBe("w1");
        return HttpResponse.json({
          ...report,
          recoveryPairs: [
            {
              workoutId: "w1",
              beforeId: "reading1",
              afterId: "reading2",
              phase: "EarlyRecovery",
              minutesBefore: 10,
              minutesAfter: 20,
              deltaSystolic: -5,
              deltaDiastolic: -2,
              deltaPulse: 3,
            },
          ],
        });
      }),
    );
    mount("w1");
    await userEvent.click(screen.getByRole("button", { name: "Apri pressione OMRON" }));
    expect(await screen.findByText("Archivio OMRON non disponibile.")).toBeInTheDocument();
    expect(await screen.findByText(/Δ -5\/-2 mmHg/)).toBeInTheDocument();
    expect(screen.queryByText("Profili assegnati")).not.toBeInTheDocument();
    expect(screen.queryByText("Nessuna misura confermata.")).not.toBeInTheDocument();
  });
});
