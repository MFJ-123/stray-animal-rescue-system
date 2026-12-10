import { expect, test } from 'vitest'
import { parseAnimalCode } from './adoption'

test('accepts a displayed animal code and its numeric forms', () => {
  for (const value of ['1', '01', '001', 'A00001', ' A000001 ', 'a1']) expect(parseAnimalCode(value)).toBe('1')
  for (const value of ['A', 'A0', '-1', '1.5', '1e2', 'B001', '9223372036854775808']) expect(parseAnimalCode(value)).toBeNull()
})
