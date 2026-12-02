import { useMemo, useState } from 'react';
import { useQuery } from 'convex/react';
import { Link, useNavigate } from 'react-router-dom';
import { api } from '../convex';
import { DataTable } from '../components/DataTable';
import { Tabs } from '../components/Tabs';
import { Alert, Button, HelpText, PageLoader, PageSection } from '../components/ui';
import { date, diseaseLabel } from '../labels';

/**
 * Outbreak validation (backend/convex/outbreakAlerts.ts, lib/outbreakValidation.ts). A barangay +
 * disease rising to Moderate or Severe is only a POTENTIAL outbreak: it waits here as "Pending
 * validation" until an admin opens it (OutbreakReviewPage) and confirms or rejects it. Until then no
 * farmer is notified and the maps show the area as "Under review" instead of its level.
 */
/** The numbers when it was flagged (outbreakAlerts.raisePending). */
export type Trigger = {
  diseaseCode: string; farms: number; farmers?: number; baselineFarms: number; threshold: number;
  monitoringStatus: string; baselineSource?: string;
};
/** A cluster in an area with no baseline (admin.dataPoorClusters): not flagged, listed for review. */
type Cluster = {
  barangay: string; municipality: string; diseaseCode: string; farms: number; reports: number; score: number;
  lastUpdated: number;
};
export type OutbreakStatus = 'pending' | 'confirmed' | 'rejected' | 'expired';
type Outbreak = {
  outbreakId: string; barangay: string; municipality: string; diseaseCode: string;
  level: 'moderate' | 'severe'; status: OutbreakStatus; source: 'automatic' | 'manual';
  declaredAt: number; message: string | null; reviewedBy: string | null; reviewedAt: number | null; note: string | null;
  confirmedAt: number | null; announcedAt: number | null; recipientsNotified: number | null;
  trigger: Trigger | null;
  current: { tier: string; farms: number; farmers: number | null; reports: number } | null;
};
type Notification = { notificationId: string; type: string; title: string; deliveryStatus: string; createdAt: number };
type Filter = 'pending' | 'confirmed' | 'rejected' | 'expired' | 'all';

export const LEVEL_BADGE = { moderate: 'badge-orange', severe: 'badge-red' } as const;
export const STATUS_LABEL: Record<OutbreakStatus, string> = {
  pending: 'PENDING VALIDATION', confirmed: 'CONFIRMED', rejected: 'REJECTED', expired: 'EXPIRED',
};
export const STATUS_BADGE: Record<OutbreakStatus, string> = {
  pending: 'badge-review', confirmed: 'badge-green', rejected: 'badge-gray', expired: 'badge-gray',
};

const area = (barangay: string, municipality: string) => (
  <div className="cell-stack"><span>{barangay}</span><span className="cell-sub">{municipality}</span></div>
);

export function triggerLine(t: Trigger, level: 'moderate' | 'severe') {
  return (
    <>
      <strong>{t.farms} farm{t.farms === 1 ? '' : 's'}</strong>
      {t.farmers != null ? ` from ${t.farmers} farmer${t.farmers === 1 ? '' : 's'}` : ''} vs usual {t.baselineFarms.toFixed(1)}/week
      {t.baselineSource === 'neighbours' ? ' (from nearby areas)' : ''}
      <span className="cell-sub">
        {' '}({level === 'severe' ? 'Severe' : 'Moderate'} at {t.threshold}
        {t.monitoringStatus === 'provisional' ? ', provisional baseline' : ''})
      </span>
    </>
  );
}

export default function OutbreaksPage() {
  const outbreaks = useQuery(api.admin.listOutbreaks, {}) as Outbreak[] | undefined;
  const notifications = useQuery(api.admin.recentNotifications, { limit: 100 }) as Notification[] | undefined;
  const clusters = useQuery(api.admin.dataPoorClusters, {}) as Cluster[] | undefined;
  const navigate = useNavigate();
  const [filter, setFilter] = useState<Filter>('pending');

  const automatic = useMemo(() => (outbreaks ?? []).filter((o) => o.source === 'automatic'), [outbreaks]);
  const matches = (o: Outbreak, f: Filter) => f === 'all' || o.status === f;
  const rows = useMemo(() => automatic.filter((o) => matches(o, filter)), [automatic, filter]);
  const count = (f: Filter) => automatic.filter((o) => matches(o, f)).length;

  if (outbreaks === undefined) return <PageLoader label="Loading outbreaks…" />;
  const pending = count('pending');

  return (
    <div className="page-stack">
      {/* ---------- Validation queue ---------- */}
      <PageSection
        title={<>Outbreak validation {pending > 0 && <span className="badge badge-review">{pending} pending</span>}</>}
        description="Potential outbreaks wait here until an admin confirms or rejects them."
        flush
      >
        <div className="card-intro">
          <HelpText summary="How validation works">
            <p>
              When a barangay's level for a disease goes up to <strong>Moderate</strong> (2× its usual level) or{' '}
              <strong>Severe</strong> (3×), it is only a <em>potential</em> outbreak. It appears here as{' '}
              <strong>Pending validation</strong> and the admins are emailed. Until someone decides, farmers are{' '}
              <strong>not</strong> notified and the maps show the area as <strong>Under review</strong> (blue-grey,
              dashed) instead of orange or red.
            </p>
            <p>
              Open one to see the scans behind it (photos, AI confidence, farms, farmers, places), the area's history
              and a map, then <strong>Confirm</strong> it, which shows the level on the maps and notifies the farmers in
              that barangay and the bordering ones once, or <strong>Reject</strong> it with a reason. A rejected one isn't
              raised again for 14 days unless more farms report. If the level drops back before anyone reviews it, it
              expires.
            </p>
          </HelpText>
          {pending > 0 && filter !== 'pending' && (
            <Alert variant="warning">{pending} potential outbreak{pending === 1 ? '' : 's'} waiting for validation.</Alert>
          )}
          <Tabs value={filter} onChange={(v) => setFilter(v as Filter)} label="Filter outbreaks" tabs={[
            { id: 'pending', label: 'Pending', count: pending },
            { id: 'confirmed', label: 'Confirmed', count: count('confirmed') },
            { id: 'rejected', label: 'Rejected', count: count('rejected') },
            { id: 'expired', label: 'Expired', count: count('expired') },
            { id: 'all', label: 'All', count: count('all') }]} />
        </div>
        <DataTable<Outbreak>
          data={rows}
          keyField="outbreakId"
          emptyTitle={filter === 'pending' ? 'Nothing to validate' : 'No outbreaks'}
          emptyMessage={filter === 'pending'
            ? 'No potential outbreaks are waiting. They appear here when a barangay reaches Moderate or Severe.'
            : 'No outbreaks in this list.'}
          onRowClick={(r) => navigate(`/outbreaks/${r.outbreakId}`)}
          columns={[
            { key: 'declaredAt', header: 'Detected', sortable: true, width: '150px', render: (r) => <span className="cell-date">{date(r.declaredAt)}</span> },
            { key: 'level', header: 'Level', width: '100px', render: (r) => (
              <span className={`badge ${LEVEL_BADGE[r.level]}`}>{r.level.toUpperCase()}</span>) },
            { key: 'barangay', header: 'Area', sortable: true, minWidth: '150px', render: (r) => area(r.barangay, r.municipality) },
            { key: 'diseaseCode', header: 'Disease', minWidth: '140px', render: (r) => diseaseLabel(r.diseaseCode) },
            { key: 'trigger', header: 'Why it was flagged', minWidth: '220px', hideBelow: 'md', render: (r) => r.trigger
              ? <div className="trigger-line">{triggerLine(r.trigger, r.level)}</div>
              : <span className="text-muted">—</span> },
            { key: 'status', header: 'Status', width: '170px', render: (r) => (
              <span className={`badge ${STATUS_BADGE[r.status]}`}>{STATUS_LABEL[r.status]}</span>) },
            { key: 'note', header: 'Decision', minWidth: '180px', hideBelow: 'lg', render: (r) => r.reviewedBy
              ? <span className="cell-sub">{`${r.reviewedBy} · ${date(r.reviewedAt)}${r.note ? ` — ${r.note}` : ''}`}
                  {r.status === 'confirmed' && r.recipientsNotified != null ? ` · ${r.recipientsNotified} notified` : ''}</span>
              : <span className="cell-sub">—</span> },
            { key: 'outbreakId', header: '', width: '110px', align: 'right', render: (r) => (
              <Button size="sm" variant={r.status === 'pending' ? 'primary' : 'secondary'}
                onClick={(e) => { e.stopPropagation(); navigate(`/outbreaks/${r.outbreakId}`); }}>
                {r.status === 'pending' ? 'Review' : 'Open'}
              </Button>) },
          ]}
        />
      </PageSection>

      {/* ---------- Clusters in areas without a baseline ---------- */}
      {clusters && clusters.length > 0 && (
        <PageSection
          tone="warning"
          title={<>Clusters without a baseline <span className="badge badge-orange">{clusters.length}</span></>}
          description="Not flagged automatically: there is no baseline to compare with."
          flush
        >
          <div className="card-alert">
            <Alert variant="warning">
              Many farms reported the same disease this week in a barangay where neither it nor the barangays bordering
              it have enough data yet to know what is normal, so it couldn't be flagged. Check the scans in{' '}
              <Link to="/moderation">Review</Link> and, if they look real, contact the Municipal Agriculture Office.
            </Alert>
          </div>
          <DataTable<Cluster>
            data={clusters}
            keyField={(c) => `${c.barangay}||${c.municipality}||${c.diseaseCode}`}
            emptyMessage=""
            columns={[
              { key: 'barangay', header: 'Area', minWidth: '160px', render: (c) => area(c.barangay, c.municipality) },
              { key: 'diseaseCode', header: 'Disease', render: (c) => diseaseLabel(c.diseaseCode) },
              { key: 'farms', header: 'Farms (7 days)', width: '130px', align: 'right', render: (c) => <strong className="num">{c.farms}</strong> },
              { key: 'reports', header: 'Reports', width: '100px', align: 'right', hideBelow: 'md', render: (c) => <span className="num">{c.reports}</span> },
              { key: 'lastUpdated', header: 'Last report', width: '170px', hideBelow: 'md', render: (c) => <span className="cell-date">{date(c.lastUpdated)}</span> },
            ]}
          />
        </PageSection>
      )}

      {/* ---------- Delivery log ---------- */}
      <PageSection title="Push delivery log" description="The last 100 notifications sent to farmers' phones." flush>
        <DataTable<Notification>
          data={notifications ?? []}
          loading={notifications === undefined}
          keyField="notificationId"
          emptyTitle="Nothing sent yet"
          emptyMessage="No notifications sent yet."
          searchKeys={['title', 'type']}
          searchPlaceholder="Search notifications"
          columns={[
            { key: 'createdAt', header: 'Time', sortable: true, width: '170px', render: (r) => <span className="cell-date">{date(r.createdAt)}</span> },
            { key: 'type', header: 'Type', sortable: true, width: '150px', hideBelow: 'md', render: (r) => <code className="code-chip">{r.type}</code> },
            { key: 'title', header: 'Title', minWidth: '200px' },
            { key: 'deliveryStatus', header: 'Delivery', width: '110px', render: (r) => (
              <span className={`badge badge-dot ${r.deliveryStatus === 'sent' ? 'badge-green' : r.deliveryStatus === 'failed' ? 'badge-red' : 'badge-orange'}`}>{r.deliveryStatus}</span>) },
          ]}
        />
      </PageSection>
    </div>
  );
}
