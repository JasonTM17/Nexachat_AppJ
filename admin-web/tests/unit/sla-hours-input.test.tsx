import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { I18nProvider } from '../../src/i18n';
import { SlaHoursInput } from '../../src/components/SlaHoursInput';

function Harness({ initial = '24', onCommit }: { initial?: string; onCommit?: (next: string) => void }) {
  const [value, setValue] = useState(initial);
  return (
    <I18nProvider>
      <SlaHoursInput
        value={value}
        onCommit={(next) => {
          setValue(next);
          onCommit?.(next);
        }}
      />
      <output data-testid="applied">{value}</output>
    </I18nProvider>
  );
}

describe('SlaHoursInput', () => {
  it('keeps an invalid draft explicit and reverts it on blur so display matches the applied SLA', () => {
    const committed: string[] = [];
    render(<Harness onCommit={(next) => committed.push(next)} />);
    const input = screen.getByLabelText('SLA hours');
    expect(input).toHaveValue(24);

    fireEvent.change(input, { target: { value: '1000' } });
    expect(input).toHaveValue(1000);
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('alert')).toHaveTextContent('Enter a whole number from 1 to 720.');
    // The operator is told the previous filter is still the one being applied.
    expect(screen.getByText('Still filtering by 24h until this is valid.')).toBeInTheDocument();
    expect(screen.getByTestId('applied')).toHaveTextContent('24');
    expect(committed).toEqual([]);

    fireEvent.blur(input);
    expect(input).toHaveValue(24);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByText(/Still filtering/)).toBeNull();
    expect(screen.getByTestId('applied')).toHaveTextContent('24');
  });

  it('commits valid values and clearing to empty, and restores the applied value on Escape', () => {
    const committed: string[] = [];
    render(<Harness initial="12" onCommit={(next) => committed.push(next)} />);
    const input = screen.getByLabelText('SLA hours');

    fireEvent.change(input, { target: { value: '48' } });
    expect(committed).toEqual(['48']);
    expect(screen.getByTestId('applied')).toHaveTextContent('48');
    expect(screen.queryByText(/Still filtering/)).toBeNull();

    fireEvent.change(input, { target: { value: '0' } });
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Still filtering by 48h until this is valid.')).toBeInTheDocument();
    expect(screen.getByTestId('applied')).toHaveTextContent('48');
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(input).toHaveValue(48);
    expect(screen.queryByRole('alert')).toBeNull();

    fireEvent.change(input, { target: { value: '' } });
    expect(committed).toEqual(['48', '']);
    expect(screen.getByTestId('applied')).toHaveTextContent('');
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
