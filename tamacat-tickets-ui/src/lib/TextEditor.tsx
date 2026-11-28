import { useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Spinner from '@cloudscape-design/components/spinner';
import Tabs from '@cloudscape-design/components/tabs';
import Textarea from '@cloudscape-design/components/textarea';

import { api, errorText } from './api';
import { t } from './boot';

/** A formatted text (sanitized on the server, T-109). */
export function WikiText({ html }: { html: string }) {
  return <div className="ttkt-wiki" dangerouslySetInnerHTML={{ __html: html }} />;
}

/**
 * A text area with Redmine's "Preview" tab: the server renders the text as it will be shown
 * (links resolved for the issue or project).
 */
export function TextEditor(props: {
  value: string;
  onChange: (v: string) => void;
  rows?: number;
  ariaLabel?: string;
  issueId?: number;
  project?: string;
}) {
  const [tab, setTab] = useState('edit');
  const [html, setHtml] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const preview = () => {
    setHtml(null);
    setError(null);
    api
      .post<{ html: string }>('/api/preview', {
        text: props.value,
        issueId: props.issueId ?? null,
        project: props.issueId ? null : props.project ?? null,
      })
      .then((r) => setHtml(r.html))
      .catch((e) => setError(errorText(e)));
  };
  return (
    <Tabs
      variant="container"
      activeTabId={tab}
      onChange={(e) => {
        setTab(e.detail.activeTabId);
        if (e.detail.activeTabId === 'preview') preview();
      }}
      tabs={[
        {
          id: 'edit',
          label: t('text.edit'),
          content: (
            <Textarea value={props.value} rows={props.rows ?? 6} ariaLabel={props.ariaLabel}
              onChange={(e) => props.onChange(e.detail.value)} />
          ),
        },
        {
          id: 'preview',
          label: t('text.preview'),
          content: error ? (
            <Box color="text-status-error">{error}</Box>
          ) : html === null ? (
            <Spinner />
          ) : html === '' ? (
            <Box color="text-body-secondary">{t('text.empty')}</Box>
          ) : (
            <WikiText html={html} />
          ),
        },
      ]}
    />
  );
}
