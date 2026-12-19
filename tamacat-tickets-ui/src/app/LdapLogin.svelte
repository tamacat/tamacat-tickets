<script lang="ts" module>
  export interface LdapUser {
    login: string;
    firstname: string;
    lastname: string;
    mail: string;
    authSourceId: number;
  }
</script>

<script lang="ts">
  import { api } from '../lib/api';

  /** The login of a new user, with the users of the LDAP sources suggested (Redmine's autocomplete_for_new_user, T-404). */
  let { value = $bindable(), onfound }: { value: string; onfound: (u: LdapUser) => void } = $props();
  let found = $state.raw<LdapUser[]>([]);
  let timer: number | undefined;

  function search() {
    window.clearTimeout(timer);
    const term = value;
    if (term.length < 2) {
      found = [];
      return;
    }
    timer = window.setTimeout(async () => {
      const users = await api.get<{ users: LdapUser[] }>(`/api/admin/auth_sources/autocomplete?term=${encodeURIComponent(term)}`).then((r) => r.users, () => []);
      // typed on in the meantime
      if (term === value) found = users;
    }, 300);
  }
</script>

<input autocomplete="off" bind:value oninput={search} />
{#each found as u (`${u.authSourceId} ${u.login}`)}
  <button type="button" class="ghost" onclick={() => { found = []; onfound(u); }}>{u.login} <span class="muted">{`${u.firstname} ${u.lastname} ${u.mail}`.trim()}</span></button>
{/each}
