# ADR 0001: Start as a modular monolith

- Status: Accepted
- Date: 2026-12-01

## Context
AlvestX is a long-term side project with multiple research domains, evolving data schemas, and limited operational budget. Early microservices would add deployment and data-consistency costs before boundaries are understood.

## Decision
Use one Spring Boot application and PostgreSQL database initially. Organize code into domain packages and keep provider integration, web transport, and domain logic separated. Extract a service only when independent scaling, ownership, or deployment is demonstrated to be valuable.

## Consequences
Local operation and transactions are simpler. Module boundaries need discipline; package organization and architecture tests can be added as complexity grows. A modular monolith does not preclude later service extraction.
