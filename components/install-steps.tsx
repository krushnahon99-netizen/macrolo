const STEPS = [
  {
    title: 'Open the APK',
    body: (fileName: string) => (
      <>
        Open <span className="font-mono text-sm">{fileName}</span> from your notifications or
        Downloads. Allow <strong className="font-semibold text-foreground">Install unknown apps</strong>{' '}
        when Android asks.
      </>
    ),
  },
  {
    title: 'Turn on Replay in Accessibility',
    body: () => (
      <>
        Open Replay and tap <strong className="font-semibold text-foreground">Open Accessibility settings</strong>.
        Go to <strong className="font-semibold text-foreground">Installed apps</strong> (or Downloaded
        apps), choose Replay and turn it on.
      </>
    ),
    note: (
      <>
        Switch greyed out on Android 13+? Open Settings, then Apps, then Replay, tap the three-dot
        menu and choose <strong className="font-semibold text-foreground">Allow restricted settings</strong>.
      </>
    ),
  },
  {
    title: 'Record your first task',
    body: () => (
      <>
        Tap <strong className="font-semibold text-foreground">Record new task</strong>, do the steps
        the way you normally would, then tap <strong className="font-semibold text-foreground">Stop</strong>{' '}
        on the floating bar and give it a name.
      </>
    ),
  },
]

export function InstallSteps({ fileName }: { fileName: string }) {
  return (
    <section aria-labelledby="install-heading" className="flex flex-col gap-6">
      <h2 id="install-heading" className="text-2xl font-bold tracking-tight text-balance md:text-3xl">
        Install in three steps
      </h2>
      <ol className="flex flex-col gap-4 md:flex-row">
        {STEPS.map((step, index) => (
          <li key={step.title} className="flex flex-1 gap-4 rounded-3xl bg-card p-5 md:flex-col md:p-6">
            <span
              aria-hidden="true"
              className="flex size-8 shrink-0 items-center justify-center rounded-full bg-foreground font-mono text-sm font-bold text-card"
            >
              {index + 1}
            </span>
            <div className="flex flex-col gap-2">
              <h3 className="text-base font-bold">{step.title}</h3>
              <p className="text-sm leading-relaxed text-muted-foreground text-pretty">{step.body(fileName)}</p>
              {step.note && (
                <p className="rounded-xl bg-muted p-3 text-sm leading-relaxed text-muted-foreground text-pretty">
                  {step.note}
                </p>
              )}
            </div>
          </li>
        ))}
      </ol>
    </section>
  )
}
