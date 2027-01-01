import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { RouteLine } from '../RouteLine';

describe('RouteLine motif', () => {
  it('renders accessible journey stops for visual comparison', () => {
    render(<RouteLine stops={['KVR', 'NRM', 'GDP']} />);
    expect(screen.getByLabelText(/Journey route: KVR to NRM to GDP/i)).toBeInTheDocument();
    expect(screen.getByText('KVR')).toBeInTheDocument();
    expect(screen.getByText('NRM')).toBeInTheDocument();
    expect(screen.getByText('GDP')).toBeInTheDocument();
  });
});
