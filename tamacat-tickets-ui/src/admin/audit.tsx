import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Badge from '@cloudscape-design/components/badge';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import DatePicker from '@cloudscape-design/components/date-picker';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Pagination from '@cloudscape-design/components/pagination';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { t } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { AdminShell, useAdminFlash } from './common';

interface Entry {
  id: number;
  occurredAt: string;
  userId: number | null;
  login: string | null;
  remoteIp: string | null;
  category: string;
  action: string;
  targetType: string | null;
  targetId: string | null;
  result: string;
  detail: string | null;
}

const PAGE = 50;

const CATEGORIES: [string, string][] = [
  ['', 'admin.audit.any'],
  ['auth', 'admin.audit.category.auth'],
  ['admin', 'admin.audit.category.admin'],
];

const RESULTS: [string, string][] = [
  ['', 'admin.audit.any'],
  ['SUCCESS', 'admin.audit.result.SUCCESS'],
  ['FAILURE', 'admin.audit.result.FAILURE'],
  ['DENIED', 'admin.audit.result.DENIED'],
];

interface Filter {
  login: string;
  action: string;
  category: string;
  result: string;
  from: string;
  to: string;
}

/** The start of a day (YYYY-MM-DD) in the browser's zone, as an instant; the day after for the end. */
function dayStart(day: string, next = false): string {
  if (!day) return '';
  const [y, m, d] = day.split('-').map(Number);
  return new Date(y, m - 1, d + (next ? 1 : 0)).toISOString();
}

function option(list: [string, string][], v: string) {
  const o = list.find(([x]) => x === v) ?? list[0];
  return { value: o[0], label: t(o[1]) };
}

/** The audit log (T-307): administration changes and authentication events, newest first. */
export function AuditLogPage() {
  const [flash, push] = useAdminFlash();
  const [filter, setFilter] = useState<Filter>({ login: '', action: '', category: '', result: '', from: '', to: '' });
  const [page, setPage] = useState(1);
  const [rows, setRows] = useState<Entry[]>([]);
  const [total, setTotal] = useState(0);
  const [persistent, setPersistent] = useState(true);
  const [loading, setLoading] = useState(true);

  const load = (f = filter, p = page) => {
    const q = new URLSearchParams({
      login: f.login,
      action: f.action,
      category: f.category,
      result: f.result,
      from: dayStart(f.from),
      to: dayStart(f.to, true),
      offset: String((p - 1) * PAGE),
      limit: String(PAGE),
    });
    setLoading(true);
    api
      .get<{ persistent: boolean; total: number; entries: Entry[] }>(`/api/admin/audit?${q}`)
      .then((r) => {
        setRows(r.entries);
        setTotal(r.total);
        setPersistent(r.persistent);
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setLoading(false));
  };

  useEffect(() => load(), []);

  const set = (k: keyof Filter, v: string) => setFilter({ ...filter, [k]: v });
  const search = () => {
    setPage(1);
    load(filter, 1);
  };

  return (
    <AdminShell crumbs={[{ text: t('admin.audit.title'), href: '/admin/audit' }]} flash={flash} contentType="table">
      <SpaceBetween size="m">
        {!persistent && <Alert type="warning">{t('admin.audit.memory')}</Alert>}
        <Table
          variant="full-page"
          loading={loading}
          loadingText={t('common.loading')}
          items={rows}
          trackBy="id"
          wrapLines
          header={
            <Header variant="awsui-h1-sticky" counter={loading ? undefined : `(${total})`} description={t('admin.audit.description')}>
              {t('admin.audit.title')}
            </Header>
          }
          filter={
            <form
              onSubmit={(e) => {
                e.preventDefault();
                search();
              }}
            >
              <SpaceBetween direction="horizontal" size="s" alignItems="end">
                <FormField label={t('admin.audit.login')}>
                  <Input value={filter.login} onChange={(e) => set('login', e.detail.value)} />
                </FormField>
                <FormField label={t('admin.audit.action')}>
                  <Input value={filter.action} onChange={(e) => set('action', e.detail.value)} />
                </FormField>
                <FormField label={t('admin.audit.category')}>
                  <Select selectedOption={option(CATEGORIES, filter.category)}
                    options={CATEGORIES.map(([v, k]) => ({ value: v, label: t(k) }))}
                    onChange={(e) => set('category', e.detail.selectedOption.value ?? '')} />
                </FormField>
                <FormField label={t('admin.audit.result')}>
                  <Select selectedOption={option(RESULTS, filter.result)}
                    options={RESULTS.map(([v, k]) => ({ value: v, label: t(k) }))}
                    onChange={(e) => set('result', e.detail.selectedOption.value ?? '')} />
                </FormField>
                <FormField label={t('admin.audit.from')}>
                  <DatePicker value={filter.from} placeholder="YYYY/MM/DD" onChange={(e) => set('from', e.detail.value)} />
                </FormField>
                <FormField label={t('admin.audit.to')}>
                  <DatePicker value={filter.to} placeholder="YYYY/MM/DD" onChange={(e) => set('to', e.detail.value)} />
                </FormField>
                <Button formAction="submit" iconName="search">{t('admin.audit.search')}</Button>
              </SpaceBetween>
            </form>
          }
          pagination={
            <Pagination currentPageIndex={page} pagesCount={Math.max(1, Math.ceil(total / PAGE))}
              onChange={(e) => {
                setPage(e.detail.currentPageIndex);
                load(filter, e.detail.currentPageIndex);
              }} />
          }
          empty={<Box textAlign="center" color="text-body-secondary">{t('admin.audit.none')}</Box>}
          columnDefinitions={[
            { id: 'time', header: t('admin.audit.time'), cell: (e) => formatTime(e.occurredAt) },
            { id: 'login', header: t('admin.audit.login'), cell: (e) => e.login ?? '' },
            { id: 'ip', header: t('admin.audit.ip'), cell: (e) => e.remoteIp ?? '' },
            { id: 'category', header: t('admin.audit.category'), cell: (e) => t(`admin.audit.category.${e.category}`) },
            { id: 'action', header: t('admin.audit.action'), cell: (e) => <code>{e.action}</code> },
            { id: 'target', header: t('admin.audit.target'), cell: (e) => [e.targetType, e.targetId].filter((x) => x).join(' #') },
            {
              id: 'result',
              header: t('admin.audit.result'),
              cell: (e) => (
                <Badge color={e.result === 'SUCCESS' ? 'green' : e.result === 'DENIED' ? 'grey' : 'red'}>
                  {t(`admin.audit.result.${e.result}`)}
                </Badge>
              ),
            },
            { id: 'detail', header: t('admin.audit.detail'), cell: (e) => (e.detail ? <code>{e.detail}</code> : '') },
          ]}
        />
      </SpaceBetween>
    </AdminShell>
  );
}
