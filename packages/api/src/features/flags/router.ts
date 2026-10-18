import z from "zod";
import { env } from "@reactive-resume/env/server";
import { appVersion } from "../../app-version";
import { minimumAppBuild } from "../../compatibility";
import { publicProcedure } from "../../context";
import { isCareerSchedulingEnabled } from "../career/runner";

export type FeatureFlags = {
	minimumAppBuild: { ios: number; android: number };
	serverVersion: string;
	disableSignups: boolean;
	disableEmailAuth: boolean;
	allowGuestLogin: boolean;
	smtpEnabled: boolean;
	careerSchedulingEnabled?: boolean;
};

// Mirrors isSmtpEnabled() in packages/email/src/transport.ts (kept local to avoid an api -> email dependency).
const isSmtpEnabled = () => Boolean(env.SMTP_HOST && env.SMTP_USER && env.SMTP_PASS && env.SMTP_FROM);

export const flagsRouter = {
	get: publicProcedure
		.route({
			method: "GET",
			path: "/flags",
			tags: ["Feature Flags"],
			operationId: "getFeatureFlags",
			summary: "Get feature flags",
			description:
				"Returns the current feature flags for this Reactive Resume instance. Feature flags control instance-wide settings such as whether new user signups or email-based authentication are disabled. No authentication required.",
			successDescription: "The current feature flags for this instance.",
		})
		.input(z.object({}).optional())
		.output(
			z.object({
				minimumAppBuild: z
					.object({ ios: z.number().int().positive(), android: z.number().int().positive() })
					.describe("Minimum supported native app build per platform."),
				serverVersion: z.string().describe("The running server application version."),
				disableSignups: z.boolean().describe("Whether new user signups are disabled on this instance."),
				disableEmailAuth: z.boolean().describe("Whether email-based authentication is disabled on this instance."),
				allowGuestLogin: z.boolean().describe("Whether visitors can continue as a guest on this instance."),
				smtpEnabled: z.boolean().describe("Whether outbound email (SMTP) is configured on this instance."),
				careerSchedulingEnabled: z
					.boolean()
					.describe("Whether scheduled career work is configured on this deployment."),
			}),
		)
		.handler(() => ({
			minimumAppBuild,
			serverVersion: appVersion,
			disableSignups: env.FLAG_DISABLE_SIGNUPS,
			disableEmailAuth: env.FLAG_DISABLE_EMAIL_AUTH,
			allowGuestLogin: env.FLAG_ENABLE_GUEST_LOGIN && !env.FLAG_DISABLE_SIGNUPS,
			smtpEnabled: isSmtpEnabled(),
			careerSchedulingEnabled: isCareerSchedulingEnabled(),
		})),
};
