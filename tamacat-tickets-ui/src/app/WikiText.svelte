<script lang="ts">
  /** A formatted text (sanitized on the server, T-109; macros, T-202). */
  let { html }: { html: string } = $props();

  /**
   * {{collapse}}: Redmine toggles with an inline onclick, which the CSP forbids; the links are handled here
   * instead (the hidden parts carry the hidden attribute).
   */
  function collapse(root: HTMLElement) {
    const onclick = (e: MouseEvent) => {
      const a = (e.target as HTMLElement).closest('a.collapsible');
      if (!a?.id) return;
      e.preventDefault();
      const id = a.id.replace(/-(show|hide)$/, '');
      for (const x of [`${id}-show`, `${id}-hide`, id]) {
        const el = document.getElementById(x);
        if (el) {
          el.hidden = !el.hidden;
          el.style.display = el.hidden ? 'none' : '';
        }
      }
    };
    root.addEventListener('click', onclick);
    return () => root.removeEventListener('click', onclick);
  }
</script>

<div class="ttkt-wiki" {@attach collapse}>{@html html}</div>
