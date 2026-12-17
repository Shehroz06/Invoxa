import { useState } from 'react';
import { PageHeader } from '../ui';
import EventsPage from './Events';
import AuditPage from './Audit';

export default function ActivityPage() {
  const [tab, setTab] = useState<'events' | 'audit'>('events');
  return (
    <>
      <PageHeader
        title="Activity"
        lede={tab === 'events'
          ? 'What arrived and from where (folder, upload, Gmail, Drive), and the notifications sent.'
          : 'Every step the agents, triggers and reviewers took, newest first. Human decisions show the reviewer\'s name.'}
      />
      <div className="tabs" role="tablist">
        <button role="tab" aria-selected={tab === 'events'} className={tab === 'events' ? 'tab on' : 'tab'}
                onClick={() => setTab('events')}>Events</button>
        <button role="tab" aria-selected={tab === 'audit'} className={tab === 'audit' ? 'tab on' : 'tab'}
                onClick={() => setTab('audit')}>Audit trail (every step)</button>
      </div>
      {tab === 'events' ? <EventsPage /> : <AuditPage />}
    </>
  );
}
