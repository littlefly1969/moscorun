import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router";
import { api, unwrap, type Schemas } from "../../api/client";

type Phase = Schemas["BloodPressurePhase"];
const phases: Record<Phase, string> = {
  General: "Autonoma",
  Before: "Prima",
  During: "Durante",
  ImmediateRecovery: "Recupero immediato",
  EarlyRecovery: "Recupero precoce",
  IntermediateRecovery: "Recupero intermedio",
  LateRecovery: "Recupero tardivo",
  Ambiguous: "Associazione ambigua",
};
const date = (value: string) => new Date(value).toLocaleString("it-IT");
const number = (value: number | null | undefined) =>
  value == null ? "—" : value.toLocaleString("it-IT", { maximumFractionDigits: 1 });
interface Cursor {
  asOf: string;
  beforeTime: string;
  beforeId: string;
}

export function OmronPressurePanel({ workoutId }: { workoutId?: string | undefined }) {
  const [opened, setOpened] = useState(false);
  return (
    <section className="card" aria-label="Pressione arteriosa OMRON">
      <h2>Pressione arteriosa OMRON</h2>
      <p>
        Misure confermate, archivio personale e contesto temporale degli allenamenti. Collegare il misuratore
        dall'app Android.
      </p>
      <button
        type="button"
        aria-expanded={opened}
        onClick={() => {
          setOpened(!opened);
        }}
      >
        {opened ? "Chiudi pressione OMRON" : "Apri pressione OMRON"}
      </button>
      {opened && <PressureArchive workoutId={workoutId} />}
    </section>
  );
}

function PressureArchive({ workoutId }: { workoutId?: string | undefined }) {
  const client = useQueryClient();
  const [confirmation, setConfirmation] = useState<{ id: string; kind: "reading" | "profile" } | null>(null);
  const history = useInfiniteQuery({
    queryKey: ["omron", "readings", workoutId],
    initialPageParam: null as Cursor | null,
    queryFn: ({ pageParam }) =>
      unwrap(
        api.GET("/api/v1/omron/readings", {
          params: {
            query: {
              ...(workoutId ? { workoutId } : {}),
              from: "2000-01-01T00:00:00Z",
              limit: 100,
              ...pageParam,
            },
          },
        }),
      ),
    getNextPageParam: (page) => {
      const last = page.items.at(-1);
      return page.hasMore && last
        ? { asOf: page.asOf, beforeTime: last.measuredAt, beforeId: last.id }
        : undefined;
    },
  });
  const analysis = useQuery({
    queryKey: ["omron", "analysis", workoutId],
    queryFn: () =>
      unwrap(api.GET("/api/v1/omron/analysis", { params: { query: workoutId ? { workoutId } : {} } })),
  });
  const profiles = useQuery({
    queryKey: ["omron", "profiles"],
    queryFn: () => unwrap(api.GET("/api/v1/omron/profiles")),
    enabled: !workoutId,
  });
  const mutation = useMutation({
    mutationFn: async (target: { id: string; kind: "reading" | "profile" }) => {
      const response =
        target.kind === "reading"
          ? await api.POST("/api/v1/omron/readings/{id}/exclude", { params: { path: { id: target.id } } })
          : await api.POST("/api/v1/omron/profiles/{id}/revoke", { params: { path: { id: target.id } } });
      if (!response.response.ok) throw new Error("Operazione non confermata");
    },
    onSuccess: async () => {
      setConfirmation(null);
      await client.invalidateQueries({ queryKey: ["omron"] });
    },
  });
  const rows = history.data?.pages.flatMap((page) => page.items) ?? [];
  return (
    <>
      {!workoutId && (
        <div>
          <h3>Profili assegnati</h3>
          {profiles.isPending && <p role="status">Lettura profili…</p>}
          {profiles.isError && <p role="alert">Profili non disponibili.</p>}
          {profiles.data?.length === 0 && <p>Nessun profilo assegnato.</p>}
          {profiles.data?.map((profile) => (
            <p key={profile.id}>
              Profilo {profile.userSlot} ·{" "}
              {profile.exclusiveUse ? "Uso esclusivo dichiarato" : "Uso condiviso, conferma individuale"} ·{" "}
              {profile.revokedAt ? "Revocato" : "Attivo"}{" "}
              {!profile.revokedAt && (
                <button
                  type="button"
                  onClick={() => {
                    setConfirmation({ id: profile.id, kind: "profile" });
                  }}
                >
                  Revoca profilo {profile.userSlot}
                </button>
              )}
            </p>
          ))}
        </div>
      )}
      {confirmation && (
        <div role="group" aria-label="Conferma operazione OMRON">
          <p>
            {confirmation.kind === "profile"
              ? "Revocare l'assegnazione? Le misure già confermate restano nell'archivio."
              : "Escludere definitivamente questa misura dalle analisi e dall'archivio attivo?"}
          </p>
          <button
            type="button"
            disabled={mutation.isPending}
            onClick={() => {
              mutation.mutate(confirmation);
            }}
          >
            Conferma operazione
          </button>
          <button
            type="button"
            disabled={mutation.isPending}
            onClick={() => {
              mutation.reset();
              setConfirmation(null);
            }}
          >
            Annulla
          </button>
          {mutation.isError && <p role="alert">Operazione non confermata dal server.</p>}
        </div>
      )}
      <h3>Storico</h3>
      {history.isPending && <p role="status">Lettura misure…</p>}
      {history.isError && <p role="alert">Archivio OMRON non disponibile.</p>}
      {history.isSuccess && rows.length === 0 && <p>Nessuna misura confermata.</p>}
      {rows.length > 0 && (
        <div className="table-scroll" role="region" aria-label="Misure OMRON" tabIndex={0}>
          <table>
            <thead>
              <tr>
                <th scope="col">Data</th>
                <th scope="col">Pressione (mmHg)</th>
                <th scope="col">FC (bpm)</th>
                <th scope="col">Contesto</th>
                <th scope="col">Attribuzione / qualità</th>
                <th scope="col">Azioni</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={row.id}>
                  <td>{date(row.measuredAt)}</td>
                  <td>
                    {row.systolic}/{row.diastolic}
                  </td>
                  <td>{row.pulse}</td>
                  <td>
                    {phases[row.context.phase]}{" "}
                    {row.context.candidates.map((c) => (
                      <Link key={c.workoutId} to={"/allenamenti/" + c.workoutId}>
                        Seduta ({phases[c.phase]}){" "}
                      </Link>
                    ))}
                  </td>
                  <td>
                    {row.manuallyConfirmed ? "Confermata individualmente" : "Profilo esclusivo"}
                    {row.movement ? " · Movimento" : ""}
                    {row.irregularHeartbeat ? " · Battito irregolare" : ""}
                  </td>
                  <td>
                    <button
                      type="button"
                      onClick={() => {
                        setConfirmation({ id: row.id, kind: "reading" });
                      }}
                    >
                      Escludi misura
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {history.hasNextPage && (
        <button
          type="button"
          disabled={history.isFetchingNextPage}
          onClick={() => {
            void history.fetchNextPage();
          }}
        >
          Altre misure OMRON
        </button>
      )}
      <h3>Analisi descrittiva {workoutId ? "della seduta" : "degli ultimi 90 giorni"}</h3>
      {analysis.isPending && <p role="status">Calcolo analisi…</p>}
      {analysis.isError && <p role="alert">Analisi non disponibile.</p>}
      {analysis.data && (
        <>
          <p>
            {analysis.data.readings} misure · {analysis.data.ambiguous} ambigue ·{" "}
            {analysis.data.movementExcluded} escluse per movimento
          </p>
          {analysis.data.groups.map((group) => (
            <p key={group.phase}>
              <strong>{phases[group.phase]}</strong> · n={group.count} · media {number(group.meanSystolic)}/
              {number(group.meanDiastolic)} mmHg · FC {number(group.meanPulse)} bpm · DS{" "}
              {number(group.systolicSampleDeviation)}/{number(group.diastolicSampleDeviation)} mmHg
            </p>
          ))}
          <h4>Variazioni pre/post allenamento</h4>
          {analysis.data.recoveryPairs.length === 0 && <p>Nessuna coppia non ambigua disponibile.</p>}
          {analysis.data.recoveryPairs.map((pair) => (
            <p key={pair.beforeId + "/" + pair.afterId}>
              <Link to={"/allenamenti/" + pair.workoutId}>Seduta</Link> · {phases[pair.phase]} ·{" "}
              {number(pair.minutesBefore)} min prima / {number(pair.minutesAfter)} min dopo · Δ{" "}
              {pair.deltaSystolic}/{pair.deltaDiastolic} mmHg · Δ FC {pair.deltaPulse} bpm
            </p>
          ))}
          <p className="sw-muted">
            Associazioni temporali, non causalità o diagnosi. Protocollo {analysis.data.protocol}.
          </p>
        </>
      )}
    </>
  );
}
