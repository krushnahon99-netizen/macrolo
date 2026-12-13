import { cn } from '@/lib/utils'

export function AppIcon({ className }: { className?: string }) {
  return (
    <svg
      viewBox="18 18 72 72"
      aria-hidden="true"
      className={cn('shrink-0', className)}
      xmlns="http://www.w3.org/2000/svg"
    >
      <rect x="18" y="18" width="72" height="72" rx="16" className="fill-foreground" />
      <circle cx="37" cy="54" r="6" className="fill-record" />
      <path d="M48 38 72 54 48 70Z" className="fill-card" />
    </svg>
  )
}
