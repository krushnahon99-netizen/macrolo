const FEATURES = [
  {
    term: 'Run it your way',
    detail: 'Tap Run, start it from a Home screen shortcut, or repeat it up to 100 times in a row.',
  },
  {
    term: 'Real timing',
    detail: 'Steps wait as long as you did while recording. Speed it up from 1x to 6x, or Maximum.',
  },
  {
    term: 'Edit any step',
    detail: 'Delete, reorder or re-time steps, or record new ones before or after any step.',
  },
  {
    term: 'Fresh copy and paste',
    detail: 'Copies changing values like one-time codes when the task runs, not the old ones.',
  },
  {
    term: 'Back up your tasks',
    detail: 'Save every task to a file and restore them after reinstalling or on a new phone.',
  },
]

export function FeatureList() {
  return (
    <section aria-labelledby="features-heading" className="flex flex-col gap-6">
      <h2 id="features-heading" className="text-2xl font-bold tracking-tight text-balance md:text-3xl">
        What it does
      </h2>
      <dl className="flex flex-col">
        {FEATURES.map((feature) => (
          <div key={feature.term} className="flex flex-col gap-1 border-b py-4 first:pt-0 last:border-b-0">
            <dt className="text-base font-bold">{feature.term}</dt>
            <dd className="text-sm leading-relaxed text-muted-foreground text-pretty">{feature.detail}</dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
