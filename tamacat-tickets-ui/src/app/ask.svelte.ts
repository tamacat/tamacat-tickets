// A question before something that cannot be taken back; the page frame shows it as a dialog.
export interface Question {
  title: string;
  text: string;
  /** the button that does it; "Delete" without one */
  label?: string;
  /** false: nothing is lost by it */
  danger?: boolean;
  run: () => Promise<unknown>;
}

export const asked = $state<{ question: Question | null }>({ question: null });

export function ask(question: Question): void {
  asked.question = question;
}
