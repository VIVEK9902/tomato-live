export function TomatoLogo({ size = 28 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 32 32"
      fill="none"
      aria-hidden="true"
      className="shrink-0"
    >
      <path
        d="M16 2C9.925 2 5 6.925 5 13c0 7.75 11 17 11 17s11-9.25 11-17c0-6.075-4.925-11-11-11z"
        fill="#b42318"
      />
      <circle cx="16" cy="13" r="4.8" fill="#ffffff" />
      <path
        d="M16 5.2c-.9 1.6-2.5 2-3.4 2.1 1.4.8 2.4.7 3.4-.3 1 1 2 1.1 3.4.3-.9-.1-2.5-.5-3.4-2.1z"
        fill="#166534"
      />
    </svg>
  )
}
