interface RouteLineProps {
  stops: string[];
  compact?: boolean;
}

/**
 * Original continuous route-line motif shared between printed tickets and the verifier screen.
 * Aids rapid visual comparison — never authorizes boarding on its own.
 */
export function RouteLine({ stops, compact = false }: RouteLineProps) {
  const uniqueStops = stops.length >= 2 ? stops : ['KVR', 'GDP'];
  return (
    <div
      className="route-line"
      aria-label={`Journey route: ${uniqueStops.join(' to ')}`}
      style={compact ? { padding: '6px 2px' } : undefined}
    >
      {uniqueStops.map((code, idx) => (
        <div key={`${code}-${idx}`} style={{ display: 'contents' }}>
          <div className="route-stop" style={compact ? { minWidth: 42 } : undefined}>
            <span className={`route-dot ${idx > 0 && idx < uniqueStops.length - 1 ? 'mid' : ''}`} />
            <span className="route-code" style={compact ? { fontSize: '0.76rem' } : undefined}>{code}</span>
          </div>
          {idx < uniqueStops.length - 1 && <div className="route-segment" />}
        </div>
      ))}
    </div>
  );
}
