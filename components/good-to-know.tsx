const NOTES = [
  {
    term: 'Stays on your phone',
    detail:
      'Replay has no internet permission, so your tasks never leave the phone. Backups go only where you save them.',
  },
  {
    term: 'Passwords are skipped',
    detail: 'Password fields are never recorded. Sign in once yourself and most apps keep you signed in.',
  },
  {
    term: 'Some apps say no',
    detail: 'Banking and other secure apps may block accessibility tools like Replay.',
  },
  {
    term: 'Games and maps',
    detail: 'Screens with no readable buttons fall back to tapping the exact spots you touched.',
  },
]

export function GoodToKnow() {
  return (
    <section aria-labelledby="notes-heading" className="flex flex-col gap-6 rounded-3xl bg-card p-5 md:p-8">
      <h2 id="notes-heading" className="text-2xl font-bold tracking-tight text-balance md:text-3xl">
        Good to know
      </h2>
      <dl className="flex flex-col gap-5">
        {NOTES.map((note) => (
          <div key={note.term} className="flex flex-col gap-1">
            <dt className="text-base font-bold">{note.term}</dt>
            <dd className="text-sm leading-relaxed text-muted-foreground text-pretty">{note.detail}</dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
