import { useEffect, useState, type ReactNode } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import FormField from '@cloudscape-design/components/form-field';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { Shell, useFlash, type Flash } from '../shell/Shell';

/** A change that may need the password again (Redmine's sudo mode); the password is given on the retry. */
export type Run = (password?: string) => Promise<unknown>;

/** Text of a message key; "error.role.inUse:a, b" is the message followed by the details. */
export function msg(key: string): string {
  const i = key.indexOf(':');
  return i > 0 && key.startsWith('error.') ? `${t(key.substring(0, i))}: ${key.substring(i + 1)}` : t(key);
}

/** Label of a field of the administration forms. */
export function label(field: string): string {
  return boot.messages[`admin.field.${field}`] ?? boot.messages[`admin.setting.${field}`] ?? field;
}

export function go(path: string): void {
  window.location.href = url(path);
}

const NEXT_FLASH = 'ttkt.admin.flash';

/** A success message shown by the next page (after a redirect). */
export function flashNext(text: string): void {
  sessionStorage.setItem(NEXT_FLASH, text);
}

/** Shell of the administration pages, with the "Administration" breadcrumb and the sudo modal. */
export function AdminShell({ crumbs, flash, children, contentType }: {
  crumbs: { text: string; href: string }[];
  flash: Flash[];
  children: ReactNode;
  contentType?: 'default' | 'table' | 'form';
}) {
  return (
    <Shell active="/admin" flash={flash} contentType={contentType}
      breadcrumbs={[{ text: t('admin.title'), href: '/admin' }, ...crumbs]}>
      {children}
    </Shell>
  );
}

/** Flash messages, with the one left by the previous page. */
export function useAdminFlash(): [Flash[], (type: Flash['type'], content: ReactNode) => void] {
  const [flash, push] = useFlash();
  useEffect(() => {
    const text = sessionStorage.getItem(NEXT_FLASH);
    if (text) {
      sessionStorage.removeItem(NEXT_FLASH);
      push('success', text);
    }
  }, []);
  return [flash, push];
}

/** Runs changes in sudo mode: asks for the password when the server wants it, then runs the change again. */
export function useSudo(onError: (e: unknown) => void): { withSudo: (run: Run) => Promise<void>; modal: ReactNode } {
  const [pending, setPending] = useState<Run | null>(null);
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const withSudo = (run: Run): Promise<void> =>
    run()
      .then(() => undefined)
      .catch((e) => {
        if (e instanceof ApiError && e.key === 'error.sudoRequired') {
          setPassword('');
          setError(null);
          setPending(() => run);
          return;
        }
        throw e;
      });

  const confirm = () => {
    const run = pending;
    if (!run) return;
    setBusy(true);
    run(password)
      .then(() => setPending(null))
      .catch((e) => {
        if (e instanceof ApiError && e.fields.password) {
          setError(t(e.fields.password));
        } else {
          setPending(null);
          onError(e);
        }
      })
      .finally(() => setBusy(false));
  };

  const modal = (
    <Modal visible={pending !== null} header={t('account.sudoTitle')} onDismiss={() => setPending(null)}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={() => setPending(null)}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={busy} onClick={confirm}>{t('account.sudoConfirm')}</Button>
          </SpaceBetween>
        </Box>
      }>
      <FormField label={t('field.password')} description={t('account.sudoText')} errorText={error ?? undefined}>
        <Input type="password" value={password} onChange={(e) => setPassword(e.detail.value)}
          onKeyDown={(e) => { if (e.detail.key === 'Enter') confirm(); }} />
      </FormField>
    </Modal>
  );
  return { withSudo, modal };
}

/** The field errors of a failed save: {field: key}. Other errors go to the flash. */
export function useErrors(push: (type: Flash['type'], content: ReactNode) => void) {
  const [errors, setErrors] = useState<Record<string, string>>({});
  const fail = (e: unknown) => {
    if (e instanceof ApiError && Object.keys(e.fields).length > 0) {
      setErrors(e.fields);
      window.scrollTo(0, 0);
    } else {
      push('error', errorText(e));
    }
  };
  const err = (...fields: string[]) => {
    for (const f of fields) {
      if (errors[f]) return msg(errors[f]);
    }
    return undefined;
  };
  return { errors, setErrors, fail, err };
}

/** Redmine's error explanation: one line per invalid field. */
export function ErrorSummary({ errors }: { errors: Record<string, string> }) {
  const entries = Object.entries(errors);
  if (entries.length === 0) return null;
  return (
    <Alert type="error" header={t('error.validation')}>
      <ul>
        {entries.map(([f, k]) => (
          <li key={f}>{f === 'base' || k.startsWith('error.password.') ? msg(k) : `${label(f)} ${msg(k)}`}</li>
        ))}
      </ul>
    </Alert>
  );
}

/** "1" / "0" as Redmine's check boxes send them. */
export const flag = (b: boolean | null | undefined) => (b ? '1' : '0');

export const opt = (value: string | number | null | undefined, text: string) => ({ value: value == null ? '' : String(value), label: text });

/** A group of check boxes over ids. */
export function IdChecks({ items, value, onChange, disabled }: {
  items: { id: number; name: string; depth?: number }[];
  value: number[];
  onChange: (ids: number[]) => void;
  disabled?: boolean;
}) {
  if (items.length === 0) return <Box color="text-status-inactive">{t('admin.none')}</Box>;
  return (
    <SpaceBetween size="xxs">
      {items.map((i) => (
        <div key={i.id} style={{ paddingLeft: `${(i.depth ?? 0) * 20}px` }}>
          <Checkbox checked={value.includes(i.id)} disabled={disabled}
            onChange={(e) => onChange(e.detail.checked ? [...value, i.id] : value.filter((x) => x !== i.id))}>
            {i.name}
          </Checkbox>
        </div>
      ))}
    </SpaceBetween>
  );
}

/** The ↑ ↓ buttons of a sorted list ({@code position} 1-based). */
export function MoveButtons({ position, count, onMove }: { position: number; count: number; onMove: (p: number) => void }) {
  return (
    <SpaceBetween direction="horizontal" size="xxs">
      <Button variant="inline-icon" iconName="angle-up" ariaLabel={t('admin.moveUp')} disabled={boot.readOnly || position <= 1}
        onClick={() => onMove(position - 1)} />
      <Button variant="inline-icon" iconName="angle-down" ariaLabel={t('admin.moveDown')} disabled={boot.readOnly || position >= count}
        onClick={() => onMove(position + 1)} />
    </SpaceBetween>
  );
}

/** Asks before deleting. */
export function confirmDelete(): boolean {
  return window.confirm(t('admin.confirmDelete'));
}
