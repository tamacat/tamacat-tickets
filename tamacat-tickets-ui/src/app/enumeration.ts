import type { Named } from './admin.ts';

/** A priority, time entry activity or document category. */
export interface Enumeration extends Named {
  position: number | null;
  isDefault: boolean;
  type: string;
  active: boolean;
}
