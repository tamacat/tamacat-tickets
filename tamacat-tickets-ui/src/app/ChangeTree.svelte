<script lang="ts" module>
  export interface Change {
    action: 'A' | 'M' | 'D' | 'C' | 'R';
    path: string;
    fromPath?: string | null;
    fromRevision?: string | null;
    revision?: string | null;
  }

  export interface Node {
    name: string;
    sub?: Map<string, Node>;
    change?: Change;
  }

  /** render_changeset_changes: a tree by directory, sorted by name. */
  export function changeTree(changes: Change[]): Node {
    const root: Node = { name: '', sub: new Map() };
    for (const change of changes) {
      let p = root;
      for (const name of change.path.split('/').filter((d) => d.trim() !== '')) {
        p.sub ??= new Map();
        if (!p.sub.has(name)) p.sub.set(name, { name });
        p = p.sub.get(name)!;
      }
      p.change = change;
    }
    return root;
  }
</script>

<script lang="ts">
  import { t } from '../lib/boot';
  import Self from './ChangeTree.svelte';

  let { node }: { node: Node } = $props();
  const list = $derived([...(node.sub?.values() ?? [])].sort((a, b) => (a.name < b.name ? -1 : 1)));
</script>

<ul>
  {#each list as n (n.name)}
    <li>
      {#if n.sub}
        <span aria-hidden="true">📂</span> {n.name}<Self node={n} />
      {:else if n.change}
        <b class="ttkt-change-{n.change.action}" title={t(`repository.action.${n.change.action}`)}>{n.change.action}</b>
        <span class:gone={n.change.action === 'D'}>{n.name}</span>{n.change.revision ? ` - ${n.change.revision}` : ''}
        {#if n.change.fromPath}<span class="muted">{n.change.fromPath}</span>{/if}
      {/if}
    </li>
  {/each}
</ul>

<style>
  ul {
    margin: 0;
    padding-left: 1.2rem;
    list-style: none;
  }
  .gone {
    text-decoration: line-through;
  }
</style>
