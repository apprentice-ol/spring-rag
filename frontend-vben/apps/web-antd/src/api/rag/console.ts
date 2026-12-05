import { requestClient } from '#/api/request';

export interface ConsoleOverview {
  system: {
    appName: string;
    backend: string;
    database: string;
    javaVersion: string;
  };
  stats: {
    chunks: number;
    conversations: number;
    documents: number;
    evalDatasets: number;
    evalRuns: number;
  };
  config: {
    candidateLimit: number;
    chatModel: string;
    chunkOverlap: number;
    chunkSize: number;
    contextTopK: number;
    embeddingModel: string;
    keywordEnabled: boolean;
    recallBudget: number;
    rerankEnabled: boolean;
    rerankModel: string;
    rrfK: number;
    similarityThreshold: number;
    topK: number;
    webSearchEnabled: boolean;
  };
}

export async function getOverview(): Promise<ConsoleOverview> {
  return requestClient.get<ConsoleOverview>('/console/overview');
}
