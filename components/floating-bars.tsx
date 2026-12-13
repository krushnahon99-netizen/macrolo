import { cn } from '@/lib/utils'

type Chip = { label: string; tone?: 'active' | 'stop' }

const RECORD_CHIPS: Chip[] = [
  { label: 'Back' },
  { label: 'Enter' },
  { label: 'Wait' },
  { label: 'Tap', tone: 'active' },
  { label: 'Clip' },
  { label: 'Stop', tone: 'stop' },
]

const RUN_CHIPS: Chip[] = [{ label: '2x' }, { label: 'Stop', tone: 'stop' }]

function Bar({
  dotClassName,
  status,
  chips,
  delay,
}: {
  dotClassName: string
  status: string
  chips: Chip[]
  delay: number
}) {
  return (
    <div
      aria-hidden="true"
      style={{ animationDelay: `${delay}ms`, animationFillMode: 'both' }}
      className="flex w-fit max-w-full items-center gap-1 rounded-[26px] bg-foreground py-1 pr-1 pl-2.5 shadow-xl shadow-foreground/20 motion-safe:animate-in motion-safe:fade-in motion-safe:slide-in-from-bottom-4 motion-safe:duration-700 @max-xs:gap-0.5 @max-xs:pl-2"
    >
      <span className={cn('size-2 shrink-0 rounded-full', dotClassName)} />
      <span className="whitespace-pre px-1 text-xs font-bold text-card @max-xs:text-[11px]">{status}</span>
      {chips.map((chip) => (
        <span
          key={chip.label}
          className={cn(
            'flex h-8 items-center rounded-2xl px-2 text-xs font-medium text-card @max-xs:px-1.5 @max-xs:text-[11px]',
            chip.tone === 'stop' && 'bg-record',
            chip.tone === 'active' && 'bg-primary',
            !chip.tone && 'bg-chip',
            chip.label === 'Clip' && '@max-[16.5rem]:hidden',
          )}
        >
          {chip.label}
        </span>
      ))}
    </div>
  )
}

export function FloatingBars({ className }: { className?: string }) {
  return (
    <figure className={cn('flex flex-col gap-6 rounded-3xl bg-card p-4 sm:p-5 md:p-8', className)}>
      <div className="@container flex flex-col gap-3">
        <p className="font-mono text-xs uppercase tracking-widest text-record">While you record</p>
        <Bar dotClassName="bg-record motion-safe:animate-pulse" status="REC 7" chips={RECORD_CHIPS} delay={150} />
        <p className="text-sm leading-relaxed text-muted-foreground text-pretty">
          Every tap, scroll and typed word becomes a step. Back, Enter and Wait add the ones Android
          can&apos;t see.
        </p>
      </div>
      <div className="h-px bg-border" />
      <div className="@container flex flex-col gap-3">
        <p className="font-mono text-xs uppercase tracking-widest text-primary">While it runs</p>
        <Bar dotClassName="bg-primary" status={'Step 3/10  Wait 1:45'} chips={RUN_CHIPS} delay={450} />
        <p className="text-sm leading-relaxed text-muted-foreground text-pretty">
          Replay waits as long as you did, or speeds up to 6x. Press Volume Down to stop at any time.
        </p>
      </div>
      <figcaption className="sr-only">
        The floating bar Replay shows on top of your apps: red while recording, blue while a task
        runs.
      </figcaption>
    </figure>
  )
}
