// Data passed by the page shell (/WEB-INF/jsp/page.jsp) in <script id="ttkt-bootstrap" type="application/json">.

export interface BootUser {
  id: number;
  login: string;
  name: string;
  admin: boolean;
  mustChangePassword: boolean;
}

export interface Boot {
  page: string;
  contextPath: string;
  csrfToken: string;
  locale: 'en' | 'ja';
  version: string;
  /** the database has migrations unknown to Redmine 7.0.3: nothing can be changed */
  readOnly: boolean;
  /** T-404: LDAP authentication on (TTKT_LDAP_ENABLED; off by default) */
  ldap?: boolean;
  messages: Record<string, string>;
  user?: BootUser;
  /** a message left by the previous request (Redmine's flash): "notice" or "error" */
  flash?: { type: 'notice' | 'error'; text: string };
  /** signed out: the sign-in page's links (lost_password, self_registration) */
  account?: { lostPassword: boolean; register: boolean; passkey?: boolean };
}

function read(): Boot {
  const el = document.getElementById('ttkt-bootstrap');
  return JSON.parse(el?.textContent ?? '{}') as Boot;
}

export const boot: Boot = read();

/** Message by key, with {name} placeholders replaced. Unknown keys are shown as-is. */
export function t(key: string, params?: Record<string, string | number>): string {
  let s = boot.messages?.[key] ?? key;
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      s = s.split(`{${k}}`).join(String(v));
    }
  }
  return s;
}

/** A context-relative path made absolute ("/issues" -> "/tickets/issues"). */
export function url(path: string): string {
  return boot.contextPath + path;
}
