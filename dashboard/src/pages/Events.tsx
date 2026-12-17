import { useState } from 'react';
import { api } from '../api';
import { Badge, Loadable, Mono, ReadMore, useLoad, when } from '../ui';

export default function EventsPage() {
  const events = useLoad(api.events);
  const notes = useLoad(api.notifications);
  const [showTicks, setShowTicks] = useState(false);
  return (
    <>
      <Loadable state={events} empty={(e) => e.length === 0} emptyText="No events yet.">
        {(all) => {
          const ticks = all.filter((e) => e.type === 'SCHEDULED_TASK').length;
          const list = showTicks ? all : all.filter((e) => e.type !== 'SCHEDULED_TASK');
          return (
          <>
          <div className="toolbar">
            <label className="check"><input type="checkbox" checked={showTicks} onChange={(e) => setShowTicks(e.target.checked)} />
              Show scheduler events ({ticks})</label>
            <button onClick={() => { events.reload(); notes.reload(); }}>Refresh</button>
          </div>
          <table>
            <thead><tr><th>When</th><th>Type</th><th>Status</th><th>Detail</th><th>Event</th></tr></thead>
            <tbody>
              {list.map((e) => (
                <tr key={e.eventId}>
                  <td className="nowrap">{when(e.updatedAt)}</td>
                  <td className="nowrap">{e.type.replace(/_/g, ' ').toLowerCase()}</td>
                  <td><Badge value={e.status} /></td>
                  <td className="why"><ReadMore text={e.detail} /></td>
                  <td><Mono>{e.eventId.slice(0, 8)}</Mono></td>
                </tr>
              ))}
            </tbody>
          </table>
          </>
          );
        }}
      </Loadable>
      <h2 className="section-title">Notifications</h2>
      <Loadable state={notes} empty={(n) => n.length === 0} emptyText="No notifications sent yet.">
        {(list) => (
          <table>
            <thead><tr><th>When</th><th>Kind</th><th>Outcome</th><th>Channel</th><th>Subject</th></tr></thead>
            <tbody>
              {list.map((n, i) => (
                <tr key={i}>
                  <td className="nowrap">{when(n.at)}</td>
                  <td>{n.kind.replace(/_/g, ' ').toLowerCase()} <span className="sub">{n.priority.toLowerCase()}</span></td>
                  <td><Badge value={n.outcome} /></td>
                  <td>{n.channel}</td>
                  <td className="why"><ReadMore text={n.subject} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Loadable>
    </>
  );
}
