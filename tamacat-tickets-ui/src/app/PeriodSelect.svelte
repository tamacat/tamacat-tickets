<script lang="ts">
  import { t } from '../lib/boot';
  import { monthName } from './days.ts';

  /** A month and a year (Redmine's select_month, select_year: 5 years before and after). */
  let { year = $bindable(), month = $bindable(), around }: { year: number; month: number; /** the year shown */ around: number } = $props();
</script>

<select aria-label={t('calendar.month')} bind:value={month}>{#each { length: 12 } as _, i (i)}<option value={i + 1}>{monthName(i + 1)}</option>{/each}</select>
<select aria-label={t('calendar.year')} bind:value={year}>{#each { length: 11 } as _, i (i)}<option value={around - 5 + i}>{around - 5 + i}</option>{/each}</select>
