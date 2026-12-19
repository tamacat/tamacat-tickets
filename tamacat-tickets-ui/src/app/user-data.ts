// A user as the administration sees one.
export interface User {
  id: number;
  login: string;
  firstname: string;
  lastname: string;
  mail: string | null;
  admin: boolean;
  status: number;
  language: string;
  mailNotification: string;
  mustChangePasswd: boolean;
  createdOn: string | null;
  lastLoginOn: string | null;
  twofaActive: boolean;
  groupIds: number[];
  /** T-404: the LDAP source the user signs in with */
  authSourceId?: number | null;
}

export const USER_STATUS: Record<number, string> = { 1: 'active', 2: 'registered', 3: 'locked' };
