// The preview page of an attachment (T-211, Redmine's /attachments/{id}): an image, a PDF, a text
// file with line numbers (Markdown and Textile formatted), a diff (inline or side by side), a
// video or sound, or a download link; the container's other files are paged through.
import { useEffect, useState, type ReactNode } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import RadioGroup from '@cloudscape-design/components/radio-group';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { attachmentPath, downloadPath } from '../lib/attachments';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { WikiText } from '../lib/TextEditor';
import { Shell, useFlash } from '../shell/Shell';

type View = 'diff' | 'image' | 'pdf' | 'text' | 'video' | 'audio' | 'other';

interface PreviewData {
  attachment: {
    id: number;
    filename: string;
    filesize: number;
    contentType: string | null;
    description: string | null;
    author: string | null;
    createdOn: string | null;
  };
  view: View;
  thumbnail: boolean;
  text?: string;
  html?: string;
  container: { type: string; id: number; label: string; path: string } | null;
  siblings: { id: number; filename: string }[];
}

/** /attachments/{id}[/{filename}] */
function idOfLocation(): number | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/attachments\/(\d+)(\/|$)/);
  return m ? Number(m[1]) : null;
}

/** number_to_human_size */
function size(n: number): string {
  if (n < 1024) return `${n} Bytes`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = n / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(1).replace(/\.0$/, '')} ${units[i]}`;
}

/** The lines of a text as Ruby's each_line shows them: no empty line after the last newline. */
function linesOf(text: string): string[] {
  const lines = text.split(/\r\n|\n|\r/);
  if (lines.length > 1 && lines[lines.length - 1] === '') lines.pop();
  return lines;
}

/** A text file with line numbers that link to #L{n} (Redmine's common/_file). */
function FileContent(props: { text: string }) {
  return (
    <div className="ttkt-filecontent">
      <table>
        <tbody>
          {linesOf(props.text).map((line, i) => (
            <tr key={i} id={`L${i + 1}`}>
              <th className="line-num">
                <a href={`#L${i + 1}`} aria-label={`${t('attachment.lineNumber')} ${i + 1}`}>
                  {i + 1}
                </a>
              </th>
              <td className="line-code">{line === '' ? ' ' : line}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

// ---- diffs (Redmine::UnifiedDiff) -----------------------------------------------------------------

interface DiffLine {
  kind: 'context' | 'del' | 'add' | 'hunk' | 'file';
  text: string;
  oldNo?: number;
  newNo?: number;
}

/** Parses a unified diff into file headers, hunk headers and numbered lines. */
function parseDiff(text: string): DiffLine[] {
  const out: DiffLine[] = [];
  let oldNo = 0;
  let newNo = 0;
  let inHunk = false;
  const lines = linesOf(text);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    const hunk = line.match(/^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@(.*)$/);
    if (hunk) {
      oldNo = Number(hunk[1]);
      newNo = Number(hunk[2]);
      inHunk = true;
      out.push({ kind: 'hunk', text: line });
    } else if (line.startsWith('--- ') && i + 1 < lines.length && lines[i + 1].startsWith('+++ ')) {
      out.push({ kind: 'file', text: `${line.substring(4).replace(/\t.*$/, '')} → ${lines[i + 1].substring(4).replace(/\t.*$/, '')}` });
      i++;
      inHunk = false;
    } else if (inHunk && line.startsWith('-')) {
      out.push({ kind: 'del', text: line.substring(1), oldNo: oldNo++ });
    } else if (inHunk && line.startsWith('+')) {
      out.push({ kind: 'add', text: line.substring(1), newNo: newNo++ });
    } else if (inHunk && (line.startsWith(' ') || line === '')) {
      out.push({ kind: 'context', text: line.substring(1), oldNo: oldNo++, newNo: newNo++ });
    } else if (inHunk && line.startsWith('\\')) {
      out.push({ kind: 'context', text: line });
    } else {
      inHunk = false;
      out.push({ kind: 'file', text: line });
    }
  }
  return out;
}

function cell(text: string, cls?: string): ReactNode {
  return <td className={`line-code${cls ? ` ${cls}` : ''}`}>{text === '' ? ' ' : text}</td>;
}

/** Inline: old and new line numbers, removed lines (diff_in) and added lines (diff_out). */
function InlineDiff(props: { lines: DiffLine[] }) {
  return (
    <div className="ttkt-filecontent">
      <table>
        <tbody>
          {props.lines.map((l, i) =>
            l.kind === 'file' || l.kind === 'hunk' ? (
              <tr key={i} className="hunk">
                <td colSpan={3}>{l.text}</td>
              </tr>
            ) : (
              <tr key={i}>
                <th className={`line-num${l.kind === 'del' ? ' diff_in' : l.kind === 'add' ? ' diff_out' : ''}`}>{l.oldNo ?? ''}</th>
                <th className={`line-num${l.kind === 'del' ? ' diff_in' : l.kind === 'add' ? ' diff_out' : ''}`}>{l.newNo ?? ''}</th>
                {cell(l.text, l.kind === 'del' ? 'diff_in' : l.kind === 'add' ? 'diff_out' : undefined)}
              </tr>
            ),
          )}
        </tbody>
      </table>
    </div>
  );
}

/** Side by side: a block of removed lines next to the block of added lines that follows it. */
function SideBySideDiff(props: { lines: DiffLine[] }) {
  const rows: ReactNode[] = [];
  const ls = props.lines;
  let i = 0;
  while (i < ls.length) {
    const l = ls[i];
    if (l.kind === 'file' || l.kind === 'hunk') {
      rows.push(
        <tr key={rows.length} className="hunk">
          <td colSpan={4}>{l.text}</td>
        </tr>,
      );
      i++;
    } else if (l.kind === 'context') {
      rows.push(
        <tr key={rows.length}>
          <th className="line-num">{l.oldNo ?? ''}</th>
          {cell(l.text)}
          <th className="line-num">{l.newNo ?? ''}</th>
          {cell(l.text)}
        </tr>,
      );
      i++;
    } else {
      const dels: DiffLine[] = [];
      const adds: DiffLine[] = [];
      while (i < ls.length && ls[i].kind === 'del') dels.push(ls[i++]);
      while (i < ls.length && ls[i].kind === 'add') adds.push(ls[i++]);
      for (let k = 0; k < Math.max(dels.length, adds.length); k++) {
        const d = dels[k];
        const a = adds[k];
        rows.push(
          <tr key={rows.length}>
            <th className={`line-num${d ? ' diff_in' : ''}`}>{d?.oldNo ?? ''}</th>
            {d ? cell(d.text, 'diff_in') : cell('')}
            <th className={`line-num${a ? ' diff_out' : ''}`}>{a?.newNo ?? ''}</th>
            {a ? cell(a.text, 'diff_out') : cell('')}
          </tr>,
        );
      }
    }
  }
  return (
    <div className="ttkt-filecontent">
      <table>
        <tbody>{rows}</tbody>
      </table>
    </div>
  );
}

function DiffView(props: { text: string }) {
  const initial = new URLSearchParams(window.location.search).get('type') === 'sbs' ? 'sbs' : 'inline';
  const [type, setType] = useState(initial);
  const lines = parseDiff(props.text);
  const change = (v: string) => {
    setType(v);
    const u = new URL(window.location.href);
    u.searchParams.set('type', v);
    window.history.replaceState(null, '', u.toString());
  };
  return (
    <SpaceBetween size="s">
      <SpaceBetween direction="horizontal" size="s" alignItems="center">
        <Box variant="span">{t('attachment.viewDiff')}:</Box>
        <RadioGroup
          value={type}
          onChange={(e) => change(e.detail.value)}
          items={[
            { value: 'inline', label: t('attachment.diffInline') },
            { value: 'sbs', label: t('attachment.diffSideBySide') },
          ]}
        />
      </SpaceBetween>
      {type === 'sbs' ? <SideBySideDiff lines={lines} /> : <InlineDiff lines={lines} />}
    </SpaceBetween>
  );
}

function NoPreview(props: { href: string }) {
  return (
    <Box color="text-body-secondary">
      {t('attachment.noPreview')} <Link href={props.href}>{t('attachment.noPreviewDownload')}</Link>
    </Box>
  );
}

function Content(props: { data: PreviewData }) {
  const { data } = props;
  const href = downloadPath(data.attachment);
  switch (data.view) {
    case 'image':
      return <img className="ttkt-filecontent-image" src={href} alt={data.attachment.filename} />;
    case 'pdf':
      return (
        <SpaceBetween size="xs">
          <Link href={href} external>
            {t('attachment.fullView')}
          </Link>
          <object className="ttkt-filecontent-pdf" data={href} type="application/pdf">
            <NoPreview href={href} />
          </object>
        </SpaceBetween>
      );
    case 'text':
      return data.html != null ? <WikiText html={data.html} /> : <FileContent text={data.text ?? ''} />;
    case 'diff':
      return <DiffView text={data.text ?? ''} />;
    case 'video':
      return (
        <video className="ttkt-filecontent-media" src={href} controls>
          <NoPreview href={href} />
        </video>
      );
    case 'audio':
      return (
        <audio className="ttkt-filecontent-media" src={href} controls>
          <NoPreview href={href} />
        </audio>
      );
    default:
      return <NoPreview href={href} />;
  }
}

function AttachmentPage() {
  const id = idOfLocation();
  const [flash, push] = useFlash();
  const [data, setData] = useState<PreviewData | null>(null);

  useEffect(() => {
    if (id == null) return;
    api
      .get<PreviewData>(`/api/attachments/${id}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, [id]);

  const index = data ? data.siblings.findIndex((s) => s.id === data.attachment.id) : -1;
  const previous = data && index > 0 ? data.siblings[index - 1] : null;
  const next = data && index >= 0 && index < data.siblings.length - 1 ? data.siblings[index + 1] : null;
  const a = data?.attachment;

  return (
    <Shell
      active={url('/')}
      flash={flash}
      breadcrumbs={[
        ...(data?.container ? [{ text: data.container.label, href: data.container.path }] : []),
        { text: a?.filename ?? t('attachment.title'), href: window.location.pathname.substring(boot.contextPath.length) },
      ]}
    >
      {!data || !a ? (
        <Spinner size="large" />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              actions={
                <Button iconName="download" href={downloadPath(a)}>
                  {`${t('attachment.download')} (${size(a.filesize)})`}
                </Button>
              }
              description={
                <>
                  {a.description ? `${a.description} - ` : ''}
                  {a.author ?? ''}, {formatTime(a.createdOn)}
                </>
              }
            >
              {data.container ? (
                <>
                  <Link variant="primary" fontSize="heading-l" href={url(data.container.path)}>
                    {data.container.label}
                  </Link>
                  {' » '}
                </>
              ) : null}
              {a.filename}
            </Header>
          }
        >
          <SpaceBetween size="m">
            <Container>
              <Content data={data} />
            </Container>
            {data.siblings.length > 1 && index >= 0 && (
              <SpaceBetween direction="horizontal" size="m" alignItems="center">
                {previous ? (
                  <Link href={attachmentPath(previous)}>{`« ${t('attachment.previous')}`}</Link>
                ) : (
                  <Box color="text-body-secondary">{`« ${t('attachment.previous')}`}</Box>
                )}
                <Box>{`${index + 1}/${data.siblings.length}`}</Box>
                {next ? (
                  <Link href={attachmentPath(next)}>{`${t('attachment.next')} »`}</Link>
                ) : (
                  <Box color="text-body-secondary">{`${t('attachment.next')} »`}</Box>
                )}
              </SpaceBetween>
            )}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

mount(<AttachmentPage />);
