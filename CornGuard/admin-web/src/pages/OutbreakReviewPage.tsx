import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery } from 'convex/react';
import { Link, useParams } from 'react-router-dom';
import { CircleMarker, GeoJSON, MapContainer, Popup, TileLayer, useMap } from 'react-leaflet';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
// @ts-ignore
import barangays from '../assets/bukidnon-barangays.json';
import { api } from '../convex';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { Alert, Button, PageLoader, PageSection } from '../components/ui';
import { date, diseaseLabel, pct } from '../labels';
import { LEVEL_BADGE, STATUS_BADGE, STATUS_LABEL, triggerLine, type OutbreakStatus, type Trigger } from './OutbreaksPage';

/**
 * One potential outbreak, with everything needed to decide whether it is real (admin.outbreakReview):
 * why it was flagged, a map of the cases, the area's weekly history, a timeline, the scans with their
 * photos and AI confidence, and earlier outbreaks there. Confirm notifies farmers (once) and shows the
 * level on the maps; Reject (reason required) sends nothing. Both are recorded with the admin and time.
 */
type Evidence = {
  recordId: string; capturedAt: number; confidence: number; modelVersion: string;
  status: 'unverified' | 'verified' | 'rejected'; inWindow: boolean; verifiedBy: string | null;
  imageUrl: string | null; farmerName: string; farmerId: string; farmerSuspended: boolean; farmName: string | null;
  latitude: number | null; longitude: number | null;
};
type Review = {
  outbreakId: string; barangay: string; municipality: string; diseaseCode: string; disease: string;
  level: 'moderate' | 'severe'; status: OutbreakStatus; declaredAt: number;
  trigger: Trigger | null;
  current: {
    tier: string; farms: number; farmers: number | null; reports: number; score: number; baselineFarms: number | null;
    moderateAt: number | null; severeAt: number | null; monitoringStatus: string; baselineSource: string;
    dataWeeks: number; neighbourAreas: string[] | null;
  } | null;
  weeks: { start: number; farms: number; hasData: boolean }[];
  evidence: Evidence[];
  past: { outbreakId: string; diseaseCode: string; level: string; status: OutbreakStatus; declaredAt: number; reviewedAt: number | null; note: string | null }[];
  decision: {
    reviewedBy: string | null; reviewedAt: number | null; note: string | null; confirmedAt: number | null;
    announcedAt: number | null; recipientsNotified: number | null; farmsAtReview: number | null;
  } | null;
};

const DAY_MS = 24 * 60 * 60 * 1000;
const shortDate = (ms: number) => new Date(ms).toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
const CASE_COLOR = { inWindow: '#c62828', older: '#696a5b', unverified: '#5c7a99' } as const;

function FitTo({ bounds }: { bounds: L.LatLngBounds | null }) {
  const map = useMap();
  useEffect(() => { if (bounds?.isValid()) map.fitBounds(bounds, { padding: [24, 24], maxZoom: 15 }); }, [bounds, map]);
  return null;
}

export default function OutbreakReviewPage() {
  const { outbreakId = '' } = useParams();
  const review = useQuery(api.admin.outbreakReview, { outbreakId }) as Review | undefined;
  const approve = useMutation(api.admin.approveOutbreak);
  const reject = useMutation(api.admin.rejectOutbreak);
  const [remarks, setRemarks] = useState('');
  const [confirming, setConfirming] = useState<'approve' | 'reject' | null>(null);
  const [error, setError] = useState('');

  const outline = useMemo(() => {
    if (!review) return null;
    const features = (barangays as any).features.filter((f: any) =>
      f.properties.barangay === review.barangay && f.properties.municipality === review.municipality);
    return { type: 'FeatureCollection', features };
  }, [review?.barangay, review?.municipality]);

  const pins = useMemo(() => (review?.evidence ?? []).filter((e) => e.latitude !== null && e.longitude !== null), [review]);
  const bounds = useMemo(() => {
    if (!review || !outline) return null;
    const b = L.geoJSON(outline as any).getBounds();
    for (const p of pins) b.extend([p.latitude!, p.longitude!]);
    return b;
  }, [outline, pins, review]);

  if (review === undefined) return <PageLoader label="Loading outbreak…" />;

  const r = review;
  const pending = r.status === 'pending';
  const verified = r.evidence.filter((e) => e.status === 'verified');
  const counted = verified.filter((e) => e.inWindow);
  const farmers = new Set(counted.map((e) => e.farmerId)).size;
  const maxWeek = Math.max(1, ...r.weeks.map((w) => w.farms), r.current?.severeAt ?? 0);

  // Timeline: verified reports per day over the last 28 days.
  const byDay = new Map<number, number>();
  for (const e of verified) {
    const day = Math.floor(e.capturedAt / DAY_MS) * DAY_MS;
    byDay.set(day, (byDay.get(day) ?? 0) + 1);
  }
  const days = [...byDay.entries()].sort((a, b) => a[0] - b[0]);
  const first = verified.length ? Math.min(...verified.map((e) => e.capturedAt)) : null;
  const last = verified.length ? Math.max(...verified.map((e) => e.capturedAt)) : null;

  const run = async () => {
    setError('');
    try {
      if (confirming === 'approve') await approve({ outbreakId: r.outbreakId, note: remarks.trim() || undefined });
      else if (confirming === 'reject') await reject({ outbreakId: r.outbreakId, reason: remarks });
    } catch (e: any) {
      setError(e?.data ?? e?.message ?? 'Action failed');
    }
  };

  return (
    <div className="page-stack outbreak-review">
      <div><Link to="/outbreaks" className="back-link">← All outbreaks</Link></div>

      {/* ---------- Summary ---------- */}
      <PageSection
        title={<>{r.disease} in {r.barangay}{' '}
          <span className={`badge ${LEVEL_BADGE[r.level]}`}>{r.level.toUpperCase()}</span>{' '}
          <span className={`badge ${STATUS_BADGE[r.status]}`}>{STATUS_LABEL[r.status]}</span></>}
        description={`${r.barangay}, ${r.municipality} · detected ${date(r.declaredAt)}`}
      >
        {pending && (
          <Alert variant="info">
            Farmers have <strong>not</strong> been notified. The maps show this area as <strong>Under review</strong> until
            you confirm or reject it.
          </Alert>
        )}
        <div className="review-facts">
          <div><span className="fact-label">Why it was flagged</span>
            <span>{r.trigger ? triggerLine(r.trigger, r.level) : '—'}</span></div>
          {r.current && <>
            <div><span className="fact-label">Now (last 7 days)</span>
              <span><strong>{r.current.farms}</strong> farm(s) from <strong>{r.current.farmers ?? '?'}</strong> farmer(s),{' '}
                {r.current.reports} verified report(s), weighted score {r.current.score.toFixed(1)}</span></div>
            <div><span className="fact-label">Usual level (baseline)</span>
              <span>{r.current.baselineFarms?.toFixed(1) ?? '—'} farm(s) a week
                {r.current.baselineSource === 'neighbours' ? ` borrowed from ${r.current.neighbourAreas?.join(', ') ?? 'nearby barangays'}` : ''}
                {' · '}{r.current.monitoringStatus === 'established' ? 'established' : r.current.monitoringStatus} ({r.current.dataWeeks} week(s) of data)</span></div>
            <div><span className="fact-label">Thresholds</span>
              <span>Moderate at {r.current.moderateAt ?? '—'} farms (2+ farmers), Severe at {r.current.severeAt ?? '—'} farms (3+ farmers)</span></div>
          </>}
          <div><span className="fact-label">Evidence</span>
            <span>{counted.length} verified scan(s) in the last 7 days from {farmers} farmer(s); {r.evidence.length} shared scan(s) of this
              disease here in 28 days ({r.evidence.filter((e) => e.status !== 'verified').length} unverified or rejected)</span></div>
        </div>
      </PageSection>

      {/* ---------- Decision ---------- */}
      <PageSection title="Decision" description={pending
        ? 'Confirm to show the level on the maps and notify farmers in and around the barangay (once). Reject if the reports don\'t indicate a real outbreak.'
        : 'Recorded for the audit trail.'}>
        {error && <Alert variant="error" onDismiss={() => setError('')}>{String(error)}</Alert>}
        {pending ? (
          <div className="review-decision">
            <label className="form-label" htmlFor="remarks">Remarks (required to reject)</label>
            <textarea id="remarks" className="form-input" rows={3} value={remarks} maxLength={500}
              placeholder="e.g. Photos confirmed rust pustules on 5 farms; MAO informed. / Photos show nutrient deficiency, not disease."
              onChange={(e) => setRemarks(e.target.value)} />
            <div className="review-actions">
              <Button variant="primary" onClick={() => setConfirming('approve')}>Confirm outbreak</Button>
              <Button variant="danger" disabled={remarks.trim().length < 5} onClick={() => setConfirming('reject')}
                title={remarks.trim().length < 5 ? 'Write the reason for rejecting first' : undefined}>Reject</Button>
            </div>
          </div>
        ) : r.status === 'expired' ? (
          <p>Expired: the level dropped back to normal before anyone reviewed it. Nothing was sent.</p>
        ) : r.decision && (
          <dl className="baseline-facts">
            <dt>Decision</dt><dd>{r.status === 'confirmed' ? 'Confirmed' : 'Rejected'} by {r.decision.reviewedBy ?? '—'} on {date(r.decision.reviewedAt)}</dd>
            <dt>{r.status === 'rejected' ? 'Reason' : 'Remarks'}</dt><dd>{r.decision.note ?? '—'}</dd>
            <dt>Farms at review</dt><dd>{r.decision.farmsAtReview ?? '—'}</dd>
            {r.status === 'confirmed' && <><dt>Farmers notified</dt>
              <dd>{r.decision.announcedAt ? `${r.decision.recipientsNotified ?? 0} on ${date(r.decision.announcedAt)}` : 'Sending…'}</dd></>}
          </dl>
        )}
      </PageSection>

      <div className="review-grid">
        {/* ---------- Map ---------- */}
        <PageSection title="Where the cases are" description="Red: verified, last 7 days · grey: verified, older · blue-grey: not verified" flush>
          <div className="review-map">
            <MapContainer center={[8.15, 125.0]} zoom={11} scrollWheelZoom={false} style={{ height: '100%', width: '100%' }}>
              <TileLayer url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
                attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' />
              {outline && <GeoJSON key={`${r.barangay}|${r.municipality}`} data={outline as any}
                style={{ color: '#1a56db', weight: 2, fillOpacity: 0.06 }} />}
              {pins.map((e) => (
                <CircleMarker key={e.recordId} center={[e.latitude!, e.longitude!]} radius={7}
                  pathOptions={{ color: '#ffffff', weight: 2, fillOpacity: 0.95,
                    fillColor: e.status !== 'verified' ? CASE_COLOR.unverified : e.inWindow ? CASE_COLOR.inWindow : CASE_COLOR.older }}>
                  <Popup>{e.farmerName}{e.farmName ? ` · ${e.farmName}` : ''}<br />{date(e.capturedAt)} · {pct(e.confidence)}</Popup>
                </CircleMarker>
              ))}
              <FitTo bounds={bounds} />
            </MapContainer>
          </div>
          {pins.length < r.evidence.length && (
            <p className="cell-sub review-note">{r.evidence.length - pins.length} scan(s) have no location and aren't on the map.</p>
          )}
        </PageSection>

        {/* ---------- History + timeline ---------- */}
        <PageSection title="History in this barangay" description="Farms reporting this disease each week (last bar = the current 7 days)">
          <div className="week-bars" role="img" aria-label="Farms per week">
            {r.weeks.map((w, i) => (
              <div key={w.start} className="week-bar" title={`${shortDate(w.start)}: ${w.hasData ? `${w.farms} farm(s)` : 'no scans that week'}`}>
                <div className={`week-bar-fill${i === r.weeks.length - 1 ? ' current' : ''}${w.hasData ? '' : ' empty'}`}
                  style={{ height: `${Math.max(w.hasData ? 4 : 2, (w.farms / maxWeek) * 100)}%` }} />
                <span className="week-bar-label">{w.farms}</span>
              </div>
            ))}
          </div>
          <p className="cell-sub">{shortDate(r.weeks[0]?.start ?? Date.now())} – today. Hatched: no scans at all that week.</p>
          <h4 className="review-subhead">Timeline</h4>
          {first === null ? <p className="text-muted">No verified reports in the last 28 days.</p> : (
            <ul className="review-timeline">
              <li><strong>First report:</strong> {date(first)}</li>
              <li><strong>Latest report:</strong> {date(last)}</li>
              <li><strong>Detected as {r.level}:</strong> {date(r.declaredAt)}</li>
              <li><strong>Reports per day:</strong> {days.map(([d, n]) => `${shortDate(d)} (${n})`).join(', ')}</li>
            </ul>
          )}
          {r.past.length > 0 && <>
            <h4 className="review-subhead">Earlier outbreaks here</h4>
            <ul className="review-timeline">
              {r.past.map((p) => (
                <li key={p.outbreakId}>
                  <Link to={`/outbreaks/${p.outbreakId}`}>{date(p.declaredAt)}</Link> · {diseaseLabel(p.diseaseCode)} ·{' '}
                  {p.level} · <span className={`badge ${STATUS_BADGE[p.status]}`}>{STATUS_LABEL[p.status]}</span>
                  {p.note ? ` — ${p.note}` : ''}
                </li>
              ))}
            </ul>
          </>}
        </PageSection>
      </div>

      {/* ---------- Evidence ---------- */}
      <PageSection title={`Scans (${r.evidence.length})`} description="Shared scans of this disease in this barangay, last 28 days, newest first">
        {r.evidence.length === 0 ? <p className="text-muted">No scans.</p> : (
          <div className="evidence-grid">
            {r.evidence.map((e) => (
              <figure key={e.recordId} className={`evidence-card${e.inWindow ? '' : ' older'}`}>
                {e.imageUrl
                  ? <a href={e.imageUrl} target="_blank" rel="noreferrer"><img src={e.imageUrl} alt={`Scan by ${e.farmerName}`} loading="lazy" /></a>
                  : <div className="evidence-noimg">No photo</div>}
                <figcaption>
                  <div><strong>{pct(e.confidence)}</strong> AI confidence{' '}
                    <span className={`badge ${e.status === 'verified' ? 'badge-green' : e.status === 'rejected' ? 'badge-red' : 'badge-gray'}`}>{e.status}</span></div>
                  <div>{e.farmerName}{e.farmerSuspended ? ' (suspended)' : ''}{e.farmName ? ` · ${e.farmName}` : ''}</div>
                  <div className="cell-sub">{date(e.capturedAt)}{e.inWindow ? ' · counted' : ''}</div>
                  {e.verifiedBy && <div className="cell-sub">Verified: {e.verifiedBy}</div>}
                  <div className="cell-sub">{e.latitude !== null ? `${e.latitude.toFixed(5)}, ${e.longitude!.toFixed(5)}` : 'No location'} · {e.modelVersion}</div>
                </figcaption>
              </figure>
            ))}
          </div>
        )}
      </PageSection>

      <ConfirmDialog
        isOpen={confirming !== null}
        onClose={() => setConfirming(null)}
        onConfirm={run}
        title={confirming === 'approve' ? 'Confirm this outbreak?' : 'Reject this outbreak?'}
        message={confirming === 'approve'
          ? `${r.disease} in ${r.barangay} will show as ${r.level} on the maps, and farmers in ${r.barangay} and the bordering barangays will be notified. This can't be undone.`
          : `Nothing will be sent and the maps keep ${r.barangay} at its usual level. It won't be raised again for 14 days unless more farms report.`}
        confirmText={confirming === 'approve' ? 'Confirm and notify farmers' : 'Reject'}
        variant={confirming === 'approve' ? 'primary' : 'danger'}
      />
    </div>
  );
}
