// Helpers of the forms.
import { ApiError, errorText, fieldError } from '../lib/api';
import { t } from '../lib/boot';

/** The text of an error that belongs to none of the given fields (their texts are shown at the fields). */
export function formError(e: unknown, ...fields: string[]): string | undefined {
  return e && !fields.some((f) => fieldError(e, f)) ? errorText(e) : undefined;
}

/** The text of a failed save: a general one with invalid fields, whose own texts are shown at the fields. */
export function problem(e: unknown, invalid: string): string {
  return e instanceof ApiError && Object.keys(e.fields).length > 0 ? t(invalid) : errorText(e);
}

/** {@attach focus}: the field has the focus when it appears. */
export function focus(el: HTMLElement): void {
  el.focus();
}

/** The rules of a new password in one line. */
export function passwordRules(r: { minLength?: number; requiredCharClasses?: string[] }): string {
  return [t('password.minLength', { count: r.minLength ?? 0 }), ...(r.requiredCharClasses ?? []).map((c) => t(`password.class.${c}`))].join(' / ');
}
