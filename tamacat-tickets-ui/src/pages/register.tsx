import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText, fieldError, setCsrfToken } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { PublicPage } from '../shell/PublicPage';

interface CustomField {
  id: number;
  name: string;
  format: string;
  required: boolean;
  possibleValues: string[];
  defaultValue?: string;
  description?: string;
}

interface RegisterForm {
  mode: 'EMAIL' | 'MANUAL' | 'AUTOMATIC' | 'AUTH_SOURCE';
  /** T-404: after an LDAP sign-in, what the directory gave (no login or password to enter) */
  authSource?: { login: string; firstname?: string; lastname?: string; mail?: string };
  minLength: number;
  requiredCharClasses: string[];
  customFields: CustomField[];
}

const LANGUAGES = [
  { value: 'en', label: 'English' },
  { value: 'ja', label: '日本語' },
];

/** Self-registration (T-304, Redmine's /account/register). */
function RegisterPage() {
  const [form, setForm] = useState<RegisterForm | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [user, setUser] = useState<Record<string, string>>({ language: boot.locale });
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .get<RegisterForm>('/api/account/register')
      .then((f) => {
        setForm(f);
        if (f.authSource) {
          const a = f.authSource;
          setUser((u) => ({ ...u, firstname: a.firstname ?? '', lastname: a.lastname ?? '', mail: a.mail ?? '' }));
        }
        const values: Record<string, string> = {};
        f.customFields.forEach((cf) => (values[String(cf.id)] = cf.defaultValue ?? ''));
        setCustom(values);
      })
      .catch(setLoadError);
  }, []);

  const set = (key: string) => (e: { detail: { value: string } }) => setUser((u) => ({ ...u, [key]: e.detail.value }));

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await api.post<{ mode: string; csrfToken?: string }>('/api/account/register', {
        user: { ...user, custom_field_values: custom },
        pref: {},
      });
      if (r.csrfToken) setCsrfToken(r.csrfToken);
      // signed in at once, or the message "check your mail" / "wait for an administrator" on the sign-in page
      window.location.href = url(r.mode === 'AUTOMATIC' || r.mode === 'AUTH_SOURCE' ? '/my/account' : '/login');
    } catch (e) {
      setError(e);
      setUser((u) => ({ ...u, password: '', password_confirmation: '' }));
      setBusy(false);
    }
  };

  if (loadError) {
    return (
      <PublicPage>
        <Alert type="error">{errorText(loadError)}</Alert>
      </PublicPage>
    );
  }
  if (!form) {
    return (
      <PublicPage>
        <Spinner />
      </PublicPage>
    );
  }
  const hint = [t('password.minLength', { count: form.minLength }), ...form.requiredCharClasses.map((c) => t(`password.class.${c}`))].join(' / ');
  const fields = ['login', 'password', 'firstname', 'lastname', 'email_address.address', ...form.customFields.map((cf) => `custom_field_values.${cf.id}`)];
  const generalError = error && !fields.some((f) => fieldError(error, f));
  return (
    <PublicPage>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          void submit();
        }}
      >
        <Form
          actions={
            <Button variant="primary" formAction="submit" loading={busy} disabled={boot.readOnly}>
              {t('account.register')}
            </Button>
          }
        >
          <Container
            header={
              <Header
                variant="h2"
                description={form.mode === 'AUTH_SOURCE' ? t('account.authSourceRegistration') : form.mode === 'EMAIL' ? t('account.registerByEmail')
                  : form.mode === 'MANUAL' ? t('account.registerByAdmin') : undefined}
              >
                {t('account.register')}
              </Header>
            }
          >
            <SpaceBetween size="l">
              {generalError ? <Alert type="error">{errorText(error)}</Alert> : null}
              <FormField label={t('field.login')} errorText={fieldError(error, 'login')}>
                {form.authSource ? <Input value={form.authSource.login} disabled />
                  : <Input value={user.login ?? ''} onChange={set('login')} autoComplete="username" autoFocus />}
              </FormField>
              {!form.authSource && (
                <>
                  <FormField label={t('field.password')} constraintText={hint} errorText={fieldError(error, 'password')}>
                    <Input type="password" value={user.password ?? ''} onChange={set('password')} autoComplete="new-password" />
                  </FormField>
                  <FormField label={t('account.passwordConfirmation')}>
                    <Input type="password" value={user.password_confirmation ?? ''} onChange={set('password_confirmation')} autoComplete="new-password" />
                  </FormField>
                </>
              )}
              <FormField label={t('account.firstname')} errorText={fieldError(error, 'firstname')}>
                <Input value={user.firstname ?? ''} onChange={set('firstname')} autoComplete="given-name" />
              </FormField>
              <FormField label={t('account.lastname')} errorText={fieldError(error, 'lastname')}>
                <Input value={user.lastname ?? ''} onChange={set('lastname')} autoComplete="family-name" />
              </FormField>
              <FormField label={t('account.mail')} errorText={fieldError(error, 'email_address.address')}>
                <Input type="email" value={user.mail ?? ''} onChange={set('mail')} autoComplete="email" />
              </FormField>
              <FormField label={t('nav.language')}>
                <Select
                  selectedOption={LANGUAGES.find((l) => l.value === user.language) ?? null}
                  onChange={(e) => setUser((u) => ({ ...u, language: e.detail.selectedOption.value ?? '' }))}
                  options={LANGUAGES}
                />
              </FormField>
              {form.customFields.map((cf) => {
                const key = String(cf.id);
                const label = cf.required ? `${cf.name} *` : cf.name;
                const err = fieldError(error, `custom_field_values.${cf.id}`);
                if (cf.format === 'list' || cf.format === 'bool') {
                  const options = (cf.format === 'bool' ? ['1', '0'] : cf.possibleValues).map((v) => ({
                    value: v,
                    label: cf.format === 'bool' ? t(v === '1' ? 'common.yes' : 'common.no') : v,
                  }));
                  const all = cf.required ? options : [{ value: '', label: '-' }, ...options];
                  return (
                    <FormField key={key} label={label} description={cf.description} errorText={err}>
                      <Select
                        selectedOption={all.find((o) => o.value === (custom[key] ?? '')) ?? null}
                        onChange={(e) => setCustom((c) => ({ ...c, [key]: e.detail.selectedOption.value ?? '' }))}
                        options={all}
                      />
                    </FormField>
                  );
                }
                return (
                  <FormField key={key} label={label} description={cf.description} errorText={err}>
                    <Input value={custom[key] ?? ''} onChange={(e) => setCustom((c) => ({ ...c, [key]: e.detail.value }))} />
                  </FormField>
                );
              })}
            </SpaceBetween>
          </Container>
        </Form>
      </form>
    </PublicPage>
  );
}

mount(<RegisterPage />);
