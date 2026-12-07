FROM node:20-slim
WORKDIR /app
COPY package.json server.js ./
RUN npm install --omit=dev
ENV PORT=7860
EXPOSE 7860
CMD ["node", "server.js"]
