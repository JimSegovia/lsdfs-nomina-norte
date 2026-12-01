import { z } from "zod";

export const searchSchema = z.object({
  table: z.enum(["empleados", "planillas", "asistencias", "areas"]),
  key: z.string().trim().min(1).max(64).regex(/^[0-9]+$/),
});

export const tableSchema = z.enum(["empleados", "planillas", "asistencias", "areas"]);
export const operationSchema = z.object({ table: tableSchema, threads: z.number().int().min(0).max(2) }).strict();
export const benchmarkSchema = z.object({ volume: z.number().int().min(1).max(10000) }).strict();
