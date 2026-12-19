<script lang="ts">
  import { t } from '../lib/boot';
  import { menuItems, type ContextMenuData, type MenuItem } from './bulk.ts';

  /**
   * Redmine's context menu of issues at a point of the window, with submenus on hover, click or the right arrow key.
   * The menu is null while it is loaded.
   */
  let { x, y, menu, listPath, onitem, onclose }: {
    x: number;
    y: number;
    menu: ContextMenuData | null;
    listPath: string;
    onitem: (id: string) => void;
    onclose: () => void;
  } = $props();

  let root: HTMLDivElement;
  let left = $state(0);
  let top = $state(0);
  const items = $derived(menu ? menuItems(menu, listPath) : []);

  // kept in the window: moved up when it would pass the bottom
  $effect(() => {
    void items;
    const box = root.firstElementChild?.getBoundingClientRect();
    left = Math.max(8, Math.min(x, window.innerWidth - (box?.width ?? 0) - 8));
    top = Math.max(8, Math.min(y, window.innerHeight - (box?.height ?? 0) - 8));
  });

  // the keyboard works in the menu from the start, and goes back to where it was
  $effect(() => {
    const before = document.activeElement as HTMLElement | null;
    return () => before?.focus();
  });
  $effect(() => {
    if (menu) entries(root.firstElementChild!)[0]?.focus();
  });

  const entries = (list: Element) => [...list.querySelectorAll<HTMLElement>(':scope > li > .ttkt-cm-item:not(.ttkt-cm-disabled)')];

  function onkeydown(e: KeyboardEvent) {
    if (e.key === 'Escape' || e.key === 'Tab') {
      e.preventDefault();
      onclose();
      return;
    }
    const at = document.activeElement as HTMLElement;
    const list = at.closest('ul');
    if (!list || !root.contains(list)) return;
    const all = entries(list);
    const i = all.indexOf(at);
    let next: HTMLElement | undefined;
    if (e.key === 'ArrowDown') next = all[(i + 1) % all.length];
    else if (e.key === 'ArrowUp') next = all[(i - 1 + all.length) % all.length];
    else if (e.key === 'ArrowRight') next = at.nextElementSibling ? openFolder(at) : undefined;
    else if (e.key === 'ArrowLeft') next = list.previousElementSibling as HTMLElement | undefined;
    else return;
    e.preventDefault();
    next?.focus();
  }

  /** The submenu is shown while the focus is in its folder (CSS): its first entry can have the focus only then. */
  function openFolder(folder: HTMLElement): HTMLElement | undefined {
    return entries(folder.nextElementSibling!)[0];
  }

  /** A submenu beside its folder, inside the window. */
  function place(li: HTMLElement) {
    const list = li.querySelector('ul');
    if (!list) return;
    const at = li.getBoundingClientRect();
    const box = list.getBoundingClientRect();
    list.style.top = `${Math.min(-4, window.innerHeight - 8 - at.top - box.height)}px`;
    const flip = at.right + box.width > window.innerWidth - 8;
    list.style.left = flip ? 'auto' : '100%';
    list.style.right = flip ? '100%' : 'auto';
  }
</script>

<svelte:window onmousedown={(e) => { if (!root.contains(e.target as Node)) onclose(); }} onresize={onclose} />
<svelte:document onscrollcapture={(e) => { if (!root.contains(e.target as Node)) onclose(); }} />

{#snippet list(entries: MenuItem[])}
  <ul role="menu">
    {#each entries as i (i.id)}
      {#if i.items}
        <li role="none" class="ttkt-cm-folder" onmouseenter={(e) => place(e.currentTarget)} onfocusin={(e) => place(e.currentTarget)}>
          <button type="button" class="ttkt-cm-item" role="menuitem" aria-haspopup="menu">{i.text}</button>
          {@render list(i.items)}
        </li>
      {:else}
        <li role="none">
          {#if i.disabled}
            <span class="ttkt-cm-item ttkt-cm-disabled" class:ttkt-cm-checked={i.checked} role="menuitem" aria-disabled="true" tabindex="-1">{i.text}</span>
          {:else if i.href}
            <a class="ttkt-cm-item" role="menuitem" href={i.href}>{i.text}</a>
          {:else}
            <button type="button" class="ttkt-cm-item" class:ttkt-cm-checked={i.checked} role={i.checked === undefined ? 'menuitem' : 'menuitemradio'} aria-checked={i.checked}
              onclick={() => { onclose(); onitem(i.id); }}>{i.text}</button>
          {/if}
        </li>
      {/if}
    {/each}
  </ul>
{/snippet}

<div bind:this={root} class="ttkt-cm" style:left="{left}px" style:top="{top}px" role="presentation" {onkeydown}>
  {#if menu}{@render list(items)}{:else}<ul><li class="ttkt-cm-item">{t('common.loading')}</li></ul>{/if}
</div>
